package org.cytoscape.rest.internal.jaxrs;

import java.util.ArrayList;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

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

import jakarta.servlet.Servlet;
import jakarta.servlet.ServletException;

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

	private final BundleContext bc;
	private final AutomationAppTracker tracker;
	private final ScheduledExecutorService executor;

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
		container = new DynamicServletContainer(buildConfig());

		Dictionary<String, Object> props = new Hashtable<>();
		props.put("osgi.http.whiteboard.servlet.pattern", "/*");
		props.put("osgi.http.whiteboard.servlet.name", "cytoscape-rest");
		props.put("osgi.http.whiteboard.servlet.asyncSupported", "true");
		registration = bc.registerService(Servlet.class, container, props);

		tracker.setChangeListener(this::scheduleReload);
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
		if (pendingReload != null)
			pendingReload.cancel(false);
		pendingReload = executor.schedule(this::reload, RELOAD_DELAY_MS, TimeUnit.MILLISECONDS);
	}

	private void reload() {
		final DynamicServletContainer c;
		synchronized (this) {
			c = container;
		}
		if (c == null)
			return;
		try {
			c.reloadWith(buildConfig());
		} catch (Throwable t) {
			logger.error("Unable to reload the Cytoscape REST application", t);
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
	 * Jersey's servlet container, but able to switch to a new application while running, and safe to be told about a
	 * new application before the HTTP whiteboard has initialised it.
	 */
	private static class DynamicServletContainer extends ServletContainer {
		private static final long serialVersionUID = 1L;

		private volatile boolean initialized;
		private volatile ResourceConfig pending;

		DynamicServletContainer(ResourceConfig rc) {
			super(rc);
		}

		@Override
		public void init() throws ServletException {
			try {
				super.init();
			} catch (Throwable t) {
				// Jetty reports a failed servlet as a bare 404; make sure the cause is visible.
				logger.error("Jersey servlet failed to initialize", t);
				if (t instanceof ServletException)
					throw (ServletException) t;
				throw new ServletException(t);
			}
			initialized = true;
			logModel();
			final ResourceConfig rc = pending;
			if (rc != null) {
				pending = null;
				reload(rc);
			}
		}

		void logModel() {
			try {
				final StringBuilder sb = new StringBuilder();
				for (Object o : getApplicationHandler().getConfiguration().getInstances())
					sb.append(' ').append(o.getClass().getSimpleName());
				logger.info("Cytoscape REST: Jersey application instances:{}", sb.length() == 0 ? " (none)" : sb);
			} catch (Throwable t) {
				logger.error("Unable to inspect the Jersey resource model", t);
			}
		}

		void reloadWith(ResourceConfig rc) {
			if (initialized) {
				reload(rc);
				logModel();
			}
			else
				pending = rc;
		}
	}
}
