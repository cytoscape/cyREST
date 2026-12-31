package org.cytoscape.rest.internal.jaxrs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.cytoscape.rest.internal.jaxrs.JaxrsWhiteboard.DynamicServletContainer;
import org.cytoscape.rest.internal.task.AutomationAppTracker;
import org.glassfish.jersey.internal.MapPropertiesDelegate;
import org.glassfish.jersey.server.ContainerRequest;
import org.glassfish.jersey.server.ResourceConfig;
import org.glassfish.jersey.server.ServerProperties;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;

import jakarta.servlet.Servlet;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Feature;
import jakarta.ws.rs.core.FeatureContext;

/** Startup races between the HTTP whiteboard initializing the servlet and the whiteboard thread reloading it. */
public class DynamicServletContainerTest {

	private static final long TIMEOUT_S = 30;

	private ExecutorService threads;
	private ServletConfig servletConfig;

	@Path("early")
	public static class EarlyResource {
		@GET
		public String get() {
			return "early";
		}
	}

	/** Stands for an app (such as NDEx) whose resources appear after the servlet was created. */
	@Path("late")
	public static class LateResource {
		@GET
		public String get() {
			return "late";
		}
	}

	/** Holds up the reload that uses it, until told to continue. */
	private static class BlockingFeature implements Feature {
		final CountDownLatch entered = new CountDownLatch(1);
		final CountDownLatch release = new CountDownLatch(1);

		@Override
		public boolean configure(FeatureContext context) {
			entered.countDown();
			try {
				release.await(TIMEOUT_S, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			return true;
		}
	}

	private static class SignalFeature implements Feature {
		final CountDownLatch entered = new CountDownLatch(1);

		@Override
		public boolean configure(FeatureContext context) {
			entered.countDown();
			return true;
		}
	}

	private static class FailingFeature implements Feature {
		@Override
		public boolean configure(FeatureContext context) {
			throw new IllegalStateException("simulated reload failure");
		}
	}

	@Before
	public void setUp() {
		threads = Executors.newCachedThreadPool();
		final ServletContext context = mock(ServletContext.class);
		when(context.getInitParameterNames()).thenAnswer(i -> Collections.emptyEnumeration());
		when(context.getAttributeNames()).thenAnswer(i -> Collections.emptyEnumeration());
		servletConfig = mock(ServletConfig.class);
		when(servletConfig.getServletContext()).thenReturn(context);
		when(servletConfig.getServletName()).thenReturn("test");
		when(servletConfig.getInitParameterNames()).thenAnswer(i -> Collections.emptyEnumeration());
	}

	@After
	public void tearDown() {
		threads.shutdownNow();
	}

	static ResourceConfig config(Object... components) {
		final ResourceConfig rc = new ResourceConfig();
		rc.property(ServerProperties.WADL_FEATURE_DISABLE, true);
		rc.property(ServerProperties.BV_FEATURE_DISABLE, true);
		for (Object component : components)
			rc.register(component);
		return rc;
	}

	static int status(DynamicServletContainer container, String path) throws Exception {
		final URI base = URI.create("http://localhost/");
		final ContainerRequest request = new ContainerRequest(base, base.resolve(path), "GET", null,
				new MapPropertiesDelegate(), null);
		return container.getDelegate().getApplicationHandler().apply(request).get(TIMEOUT_S, TimeUnit.SECONDS).getStatus();
	}

	/** The services an application consists of; stands for the service tracker. */
	private volatile Object[] services = {};
	private final AtomicInteger initFailures = new AtomicInteger();

	private DynamicServletContainer newContainer() {
		return new DynamicServletContainer(() -> config(services), initFailures::incrementAndGet);
	}

	/** A reload requested while init() is still building the application must wait for it, and must win. */
	@Test
	public void reloadDuringInitDoesNotOverlap() throws Exception {
		final DynamicServletContainer container = newContainer();
		final BlockingFeature blocking = new BlockingFeature();
		final SignalFeature signal = new SignalFeature();
		services = new Object[] { new EarlyResource(), blocking };

		final Future<?> init = threads.submit(() -> {
			container.init(servletConfig);
			return null;
		});
		assertTrue(blocking.entered.await(TIMEOUT_S, TimeUnit.SECONDS));

		services = new Object[] { new EarlyResource(), new LateResource(), signal };
		final Future<?> reload = threads.submit(() -> {
			container.reload();
			return null;
		});
		final boolean overlapped = signal.entered.await(1, TimeUnit.SECONDS);
		blocking.release.countDown();
		init.get(TIMEOUT_S, TimeUnit.SECONDS);
		reload.get(TIMEOUT_S, TimeUnit.SECONDS);

		assertFalse("two reloads ran at the same time", overlapped);
		assertEquals(200, status(container, "early"));
		assertEquals(200, status(container, "late"));
	}

	/** Whatever the interleaving, the latest services are the ones that serve requests. */
	@Test
	public void latestServicesWinUnderConcurrency() throws Exception {
		for (int i = 0; i < 100; i++) {
			services = new Object[] { new EarlyResource() };
			final DynamicServletContainer container = newContainer();
			final CyclicBarrier barrier = new CyclicBarrier(2);
			final long delayMicros = i * 200L;
			final Future<?> init = threads.submit(() -> {
				barrier.await();
				container.init(servletConfig);
				return null;
			});
			final Future<?> reload = threads.submit(() -> {
				barrier.await();
				TimeUnit.MICROSECONDS.sleep(delayMicros);
				services = new Object[] { new EarlyResource(), new LateResource() };
				container.reload();
				return null;
			});
			init.get(TIMEOUT_S, TimeUnit.SECONDS);
			reload.get(TIMEOUT_S, TimeUnit.SECONDS);
			assertEquals("iteration " + i, 200, status(container, "late"));
			container.destroy();
		}
		assertEquals(0, initFailures.get());
	}

	/** The HTTP whiteboard may take the servlet down and initialize it again. */
	@Test
	public void latestServicesSurviveReinitialization() throws Exception {
		services = new Object[] { new EarlyResource() };
		final DynamicServletContainer container = newContainer();
		container.init(servletConfig);
		services = new Object[] { new EarlyResource(), new LateResource() };
		container.reload();
		assertEquals(200, status(container, "late"));

		container.destroy();
		container.reload();
		assertNull("a destroyed servlet must not come back by itself", container.getDelegate());
		container.init(servletConfig);
		assertEquals(200, status(container, "late"));
	}

	@Test
	public void failedReloadKeepsTheRunningApplication() throws Exception {
		services = new Object[] { new EarlyResource() };
		final DynamicServletContainer container = newContainer();
		container.init(servletConfig);
		services = new Object[] { new FailingFeature() };
		try {
			container.reload();
			fail("the failure must be reported");
		} catch (IllegalStateException e) {
			// expected
		}
		assertEquals(200, status(container, "early"));

		services = new Object[] { new EarlyResource(), new LateResource() };
		container.reload();
		assertEquals(200, status(container, "early"));
		assertEquals(200, status(container, "late"));
	}

	@Test
	public void failedInitCanBeRepairedByReload() throws Exception {
		services = new Object[] { new FailingFeature() };
		final DynamicServletContainer container = newContainer();
		container.init(servletConfig);
		assertEquals(1, initFailures.get());
		final HttpServletResponse response = mock(HttpServletResponse.class);
		container.service(mock(HttpServletRequest.class), response);
		verify(response).sendError(503);

		services = new Object[] { new EarlyResource() };
		container.reload();
		assertEquals(200, status(container, "early"));
	}

	/** The whole whiteboard: a failed reload is repeated without any further service change. */
	@Test
	public void whiteboardRetriesFailedReload() throws Exception {
		final AtomicInteger remainingFailures = new AtomicInteger(2);
		final Feature failsTwice = context -> {
			if (remainingFailures.getAndDecrement() > 0)
				throw new IllegalStateException("simulated reload failure");
			return true;
		};
		final AutomationAppTracker tracker = mock(AutomationAppTracker.class);
		when(tracker.getJaxrsServices()).thenReturn(Collections.singletonList(new EarlyResource()));
		final BundleContext bc = mock(BundleContext.class);
		final AtomicReference<DynamicServletContainer> published = new AtomicReference<>();
		when(bc.registerService(eq(Servlet.class), any(Servlet.class), any())).thenAnswer(i -> {
			published.set(i.getArgument(1));
			published.get().init(servletConfig);
			return mock(ServiceRegistration.class);
		});

		final JaxrsWhiteboard whiteboard = new JaxrsWhiteboard(bc, tracker);
		try {
			// These services arrive after init() and before the change listener is set: nobody announces them
			doAnswer(i -> {
				when(tracker.getJaxrsServices())
						.thenReturn(Arrays.asList(new EarlyResource(), new LateResource(), failsTwice));
				return null;
			}).when(tracker).setChangeListener(any(Runnable.class));
			whiteboard.start();
			assertEquals(200, status(published.get(), "early"));

			final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_S);
			while (status(published.get(), "late") != 200 && System.nanoTime() < deadline)
				Thread.sleep(50);
			assertEquals(200, status(published.get(), "late"));
			assertTrue("the reload did not fail first", remainingFailures.get() < 0);
		} finally {
			whiteboard.stop();
		}
	}
}
