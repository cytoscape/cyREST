package org.cytoscape.rest.internal.jaxrs;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.cytoscape.rest.internal.resource.CORSFilter;
import org.cytoscape.rest.internal.task.AutomationAppTracker;
import org.glassfish.jersey.jackson.JacksonFeature;
import org.glassfish.jersey.server.ResourceConfig;
import org.glassfish.jersey.server.ServerProperties;
import org.glassfish.jersey.servlet.ServletContainer;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.GenericServlet;
import jakarta.servlet.Servlet;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletResponse;

/**
 * A small, self-contained JAX-RS "whiteboard" for Cytoscape.
 * <p>
 * There is no Jakarta-based release of the Aries JAX-RS Whiteboard, so whiteboardREST runs its own
 * Jersey servlet and publishes it through the OSGi HTTP Whiteboard (Karaf's Pax Web). Every OSGi service that is a JAX-RS
 * resource ({@code @Path}), a provider ({@code @Provider}) or a {@code jakarta.ws.rs.core.Feature} -- the services
 * collected by {@link AutomationAppTracker}, whether they come from this bundle or from other apps -- is registered with
 * the Jersey application. When services come and go the application is reloaded.
 * <p>
 * Apps that want to publish REST resources therefore keep doing what they did with the Aries whiteboard: register the
 * resource object as an OSGi service (optionally with {@code osgi.jaxrs.resource=true}); the only change is to use the
 * {@code jakarta.ws.rs} annotations.
 */
public class JaxrsWhiteboard {

	private static final Logger logger = LoggerFactory.getLogger(JaxrsWhiteboard.class);

	/** Wait a little after the last change so a burst of app start-ups causes a single reload. */
	private static final long RELOAD_DELAY_MS = 500;

	/** How often a failed reload is repeated (with increasing delays) before waiting for the next service change. */
	private static final int MAX_RETRIES = 5;

	private final BundleContext bc;
	private final AutomationAppTracker tracker;
	private final ScheduledExecutorService executor;
	private final AtomicInteger failures = new AtomicInteger();

	private ScheduledFuture<?> pendingReload;
	private DynamicServletContainer container;
	private ServiceRegistration<Servlet> registration;
	private boolean stopped;

	public JaxrsWhiteboard(BundleContext bc, AutomationAppTracker tracker) {
		this.bc = bc;
		this.tracker = tracker;
		this.executor = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread t = new Thread(r, "cytoscape-rest-whiteboard");
			t.setDaemon(true);
			return t;
		});
	}

	/** Publish the Jersey servlet and start following the resource services. */
	public synchronized void start() {
		if (container != null || stopped)
			return;

		installRuntimeDelegate();
		container = new DynamicServletContainer(this::buildConfig, this::scheduleRetry);

		Dictionary<String, Object> props = new Hashtable<>();
		props.put("osgi.http.whiteboard.servlet.pattern", "/*");
		props.put("osgi.http.whiteboard.servlet.name", "cytoscape-rest");
		props.put("osgi.http.whiteboard.servlet.asyncSupported", "true");
		registration = bc.registerService(Servlet.class, container, props);

		tracker.setChangeListener(this::scheduleReload);
		// Pick up services that arrived after the servlet was initialized but before the listener was set
		scheduleReload();
		logger.info("Cytoscape REST (Jersey) servlet registered with the HTTP whiteboard");
	}

	public synchronized void stop() {
		stopped = true;
		tracker.setChangeListener(null);
		if (pendingReload != null)
			pendingReload.cancel(false);
		executor.shutdownNow();
		if (registration != null) {
			try {
				registration.unregister();
			} catch (IllegalStateException e) {
				// already unregistered
			}
			registration = null;
		}
		container = null;
	}

	private synchronized void scheduleReload() {
		if (stopped || container == null)
			return;
		failures.set(0);
		if (pendingReload != null)
			pendingReload.cancel(false);
		pendingReload = executor.schedule(this::reload, RELOAD_DELAY_MS, TimeUnit.MILLISECONDS);
	}

	/**
	 * Try again after a failure. This is also called while the HTTP whiteboard initializes the servlet, possibly while
	 * another thread is inside {@link #start()} or {@link #stop()}, so it must not lock this object.
	 */
	private void scheduleRetry() {
		final int attempt = failures.incrementAndGet();
		if (attempt > MAX_RETRIES) {
			logger.error("Giving up reloading the Cytoscape REST application until REST services change");
			return;
		}
		try {
			executor.schedule(this::reload, RELOAD_DELAY_MS << (attempt - 1), TimeUnit.MILLISECONDS);
		} catch (RejectedExecutionException e) {
			// stopped
		}
	}

	private void reload() {
		final DynamicServletContainer c;
		synchronized (this) {
			c = container;
		}
		if (c == null)
			return;
		try {
			c.reload();
			failures.set(0);
		} catch (Throwable t) {
			logger.error("Unable to reload the Cytoscape REST application", t);
			scheduleRetry();
		}
	}

	/**
	 * The Jakarta REST API locates its RuntimeDelegate with a ServiceLoader, which cannot see Jersey's provider across
	 * OSGi bundles (neither bundle carries SPI Fly metadata). Install Jersey's delegate explicitly.
	 */
	private static void installRuntimeDelegate() {
		try {
			jakarta.ws.rs.ext.RuntimeDelegate.getInstance();
		} catch (RuntimeException e) {
			jakarta.ws.rs.ext.RuntimeDelegate.setInstance(new org.glassfish.jersey.server.internal.RuntimeDelegateImpl());
			logger.info("Installed Jersey RuntimeDelegate");
		}
	}

	private ResourceConfig buildConfig() {
		final ResourceConfig rc = new ResourceConfig();
		rc.setApplicationName("cytoscape-rest");
		rc.register(JacksonFeature.class);
		rc.register(ObjectMapperProvider.class);
		rc.register(CORSFilter.class);
		rc.property(ServerProperties.WADL_FEATURE_DISABLE, true);
		// Bean validation is not deployed; avoid probing for it
		rc.property(ServerProperties.BV_FEATURE_DISABLE, true);

		final List<Object> services = new ArrayList<>(tracker.getJaxrsServices());
		for (Object service : services) {
			if (service instanceof CORSFilter)
				continue; // already registered above
			logger.info("  REST service: {}", service.getClass().getName());
			rc.register(service);
		}
		logger.info("Cytoscape REST application has {} registered resource/provider service(s)", services.size());
		return rc;
	}

	/**
	 * A servlet that delegates to a Jersey {@link ServletContainer} and replaces it when the application changes.
	 * <p>
	 * {@link ServletContainer#reload(ResourceConfig)} is not used: it is not thread safe, and it shuts the running
	 * application down before it builds the new one, so that after one failure every later reload fails as well.
	 * Here the new application is built first and the running one is only replaced when that succeeded.
	 * <p>
	 * The servlet is initialized by the HTTP whiteboard on its own thread, at any time relative to {@link #reload()}, and
	 * may be destroyed and initialized again. {@code lock} serializes all of these. The configuration is always obtained
	 * while holding it, so the application built last also has the latest services. Requests never take the lock.
	 */
	static class DynamicServletContainer extends GenericServlet {
		private static final long serialVersionUID = 1L;

		private final transient Object lock = new Object();
		private final transient Supplier<ResourceConfig> configSupplier;
		private final transient Runnable initFailureHandler;

		/** Guarded by lock */
		private boolean initialized;
		private transient volatile ServletContainer delegate;

		DynamicServletContainer(Supplier<ResourceConfig> configSupplier, Runnable initFailureHandler) {
			this.configSupplier = configSupplier;
			this.initFailureHandler = initFailureHandler;
		}

		@Override
		public void init() {
			try {
				synchronized (lock) {
					initialized = true;
					replaceDelegate();
				}
			} catch (Throwable t) {
				// Do not fail the servlet: that would be permanent, while a later reload can still succeed.
				logger.error("Jersey servlet failed to initialize", t);
				initFailureHandler.run();
			}
		}

		/** Switch to an application with the current services. Before init() there is nothing to do: it will use them. */
		void reload() throws ServletException {
			synchronized (lock) {
				if (initialized)
					replaceDelegate();
			}
		}

		@Override
		public void destroy() {
			synchronized (lock) {
				initialized = false;
				final ServletContainer old = delegate;
				delegate = null;
				shutdown(old);
			}
		}

		@Override
		public void service(ServletRequest request, ServletResponse response) throws ServletException, IOException {
			final ServletContainer current = delegate;
			if (current != null)
				current.service(request, response);
			else
				((HttpServletResponse) response).sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
		}

		ServletContainer getDelegate() {
			return delegate;
		}

		/** Call with the lock held. */
		private void replaceDelegate() throws ServletException {
			final ServletContainer next = new ServletContainer(configSupplier.get());
			next.init(getServletConfig());
			final ServletContainer old = delegate;
			delegate = next;
			logModel(next);
			shutdown(old);
		}

		private static void shutdown(ServletContainer old) {
			if (old == null)
				return;
			try {
				old.destroy();
			} catch (Throwable t) {
				logger.warn("Error shutting down the previous Cytoscape REST application", t);
			}
		}

		private static void logModel(ServletContainer container) {
			try {
				final StringBuilder sb = new StringBuilder();
				for (Object o : container.getApplicationHandler().getConfiguration().getInstances())
					sb.append(' ').append(o.getClass().getSimpleName());
				logger.info("Cytoscape REST: Jersey application instances:{}", sb.length() == 0 ? " (none)" : sb);
			} catch (Throwable t) {
				logger.error("Unable to inspect the Jersey resource model", t);
			}
		}
	}
}
