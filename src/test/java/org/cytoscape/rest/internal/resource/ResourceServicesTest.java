package org.cytoscape.rest.internal.resource;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import org.cytoscape.app.event.AppsFinishedStartingEvent;
import org.cytoscape.application.CyApplicationManager;
import org.cytoscape.io.read.CyNetworkReader;
import org.cytoscape.io.read.InputStreamTaskFactory;
import org.cytoscape.io.write.CyWriter;
import org.cytoscape.io.write.VizmapWriterFactory;
import org.cytoscape.model.CyNetwork;
import org.cytoscape.model.CyNetworkManager;
import org.cytoscape.model.NetworkTestSupport;
import org.cytoscape.model.subnetwork.CyRootNetwork;
import org.cytoscape.model.subnetwork.CyRootNetworkManager;
import org.cytoscape.model.subnetwork.CySubNetwork;
import org.cytoscape.property.CyProperty;
import org.cytoscape.rest.internal.task.ResourceManager;
import org.cytoscape.service.util.CyServiceRegistrar;
import org.cytoscape.task.NetworkViewCollectionTaskFactory;
import org.cytoscape.view.model.CyNetworkView;
import org.cytoscape.view.model.CyNetworkViewManager;
import org.cytoscape.view.vizmap.VisualMappingManager;
import org.cytoscape.view.vizmap.VisualStyle;
import org.cytoscape.work.Task;
import org.cytoscape.work.TaskIterator;
import org.junit.Before;
import org.junit.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.HttpHeaders;

/** Checks that the resources find the Cytoscape services they depend on, using a registrar that stands in for OSGi. */
public class ResourceServicesTest {

	private static final String CX_READER = "cytoscapeCxNetworkReaderFactory";
	private static final String CX2_READER = "cytoscapeCx2NetworkReaderFactory";

	private final Map<Object, Map<String, String>> published = new HashMap<>();
	private final Map<Class<?>, Object> services = new HashMap<>();
	private final List<Object> networks = new ArrayList<>();

	private final CyNetwork network = new NetworkTestSupport().getNetwork();
	private final CyNetworkView view = mock(CyNetworkView.class);
	private final VisualStyle style = mock(VisualStyle.class);
	private ResourceManager manager;

	@Before
	public void setUp() {
		final CyNetworkManager networkManager = mock(CyNetworkManager.class);
		when(networkManager.getNetwork(network.getSUID())).thenReturn(network);
		when(networkManager.getNetworkSet()).thenReturn(Collections.emptySet());
		doAnswer(call -> networks.add(call.getArgument(0))).when(networkManager).addNetwork(any());
		services.put(CyNetworkManager.class, networkManager);

		final CyNetworkViewManager viewManager = mock(CyNetworkViewManager.class);
		when(viewManager.getNetworkViews(network)).thenReturn(Collections.singletonList(view));
		when(viewManager.getNetworkViewSet()).thenReturn(Collections.singleton(view));
		services.put(CyNetworkViewManager.class, viewManager);

		when(style.getTitle()).thenReturn("My style");
		final VisualMappingManager styleManager = mock(VisualMappingManager.class);
		when(styleManager.getAllVisualStyles()).thenReturn(Collections.singleton(style));
		when(styleManager.getVisualStyle(any())).thenReturn(style);
		services.put(VisualMappingManager.class, styleManager);

		services.put(CyApplicationManager.class, mock(CyApplicationManager.class));
		services.put(CyRootNetworkManager.class, mock(CyRootNetworkManager.class));

		manager = new ResourceManager(registrar(), null, null, null, null, "1234");
	}

	@Test
	public void networkNamesKeepTheirPath() throws Exception {
		final Method method = NetworkNameResource.class.getMethod("getNetworksNames", String.class, String.class);

		assertTrue(method.isAnnotationPresent(GET.class));
		assertEquals("/v1/networks.names", NetworkNameResource.class.getAnnotation(Path.class).value()
				+ method.getAnnotation(Path.class).value());
	}

	@Test
	public void statusReportsWhenAllAppsHaveStarted() throws Exception {
		final MiscResource resource = start(new MiscResource());
		assertFalse(resource.getStatus().getAllAppsStarted());

		manager.getAllAppsStartedListener().handleEvent(new AppsFinishedStartingEvent(this));

		assertTrue(resource.getStatus().getAllAppsStarted());
	}

	@Test
	public void getsACollectionTable() throws Exception {
		final CyRootNetwork root = ((CySubNetwork) network).getRootNetwork();
		root.getRow(root).set(CyNetwork.NAME, "My collection");
		final CyRootNetworkManager roots = mock(CyRootNetworkManager.class);
		when(roots.getRootNetwork(network)).thenReturn(root);
		services.put(CyRootNetworkManager.class, roots);
		when(((CyNetworkManager) services.get(CyNetworkManager.class)).getNetworkSet())
				.thenReturn(Collections.singleton(network));
		final CollectionResource resource = start(new CollectionResource());

		final String json = (String) resource.getRootTable(root.getSUID(), "default").getEntity();

		assertEquals("My collection", new ObjectMapper().readTree(json).path("rows").path(0).path("name").asText());
	}

	@Test
	public void clearsEdgeBends() throws Exception {
		final Task task = mock(Task.class);
		final NetworkViewCollectionTaskFactory factory = mock(NetworkViewCollectionTaskFactory.class);
		when(factory.createTaskIterator(any())).thenReturn(new TaskIterator(task));
		services.put(NetworkViewCollectionTaskFactory.class, factory);
		final AlgorithmicResource resource = start(new AlgorithmicResource());

		resource.clearAllEdgeBends(network.getSUID());

		verify(factory).createTaskIterator(Collections.singletonList(view));
		verify(task).run(any());
	}

	@Test
	public void getsAStyleInCytoscapeJsFormat() throws Exception {
		publish(new CytoscapeJsVisualStyleWriterFactory(), Collections.emptyMap());
		final StyleResource resource = start(new StyleResource());

		assertEquals("[\"My style\"]", resource.getStyle("My style"));
	}

	@Test
	public void listsProperties() throws Exception {
		final Properties values = new Properties();
		values.setProperty("rest.port", "1234");
		@SuppressWarnings("unchecked")
		final CyProperty<Properties> property = mock(CyProperty.class);
		when(property.getName()).thenReturn("cytoscape3");
		when(property.getProperties()).thenReturn(values);
		publish(property, Collections.singletonMap("cyPropertyName", "cytoscape3.props"));
		final PropertiesResource resource = start(new PropertiesResource());

		assertEquals(Collections.singletonList("cytoscape3.props"), resource.getPropertyNamespaceList().data);
		assertEquals(Collections.singletonList("rest.port"), resource.getPropertyList("cytoscape3.props").data);
	}

	@Test
	public void createsANetworkFromCx() throws Exception {
		assertCreatesNetwork(CX_READER, "cx");
	}

	@Test
	public void createsANetworkFromCx2() throws Exception {
		assertCreatesNetwork(CX2_READER, "cx2");
	}

	@Test
	public void keepsTheCollectionNameUnlessOneIsGiven() throws Exception {
		final CyRootNetwork root = ((CySubNetwork) network).getRootNetwork();
		root.getRow(root).set(CyNetwork.NAME, "From the file");

		create(CX2_READER, "cx2", null);
		assertEquals("From the file", root.getRow(root).get(CyNetwork.NAME, String.class));

		create(CX2_READER, "cx2", "My collection");
		assertEquals("My collection", root.getRow(root).get(CyNetwork.NAME, String.class));
	}

	private void assertCreatesNetwork(final String readerId, final String format) throws Exception {
		assertEquals("{\"networkSUID\":" + network.getSUID() + "}", create(readerId, format, "My collection"));
		assertEquals(Collections.singletonList(network), networks);
	}

	private String create(final String readerId, final String format, final String collection) throws Exception {
		final CyNetworkReader reader = mock(CyNetworkReader.class);
		when(reader.getNetworks()).thenReturn(new CyNetwork[] { network });
		when(reader.buildCyNetworkView(network)).thenReturn(view);
		final InputStreamTaskFactory factory = mock(InputStreamTaskFactory.class);
		when(factory.createTaskIterator(any(), any())).thenReturn(new TaskIterator(reader));
		published.clear();
		publish(factory, Collections.singletonMap("id", readerId));
		final NetworkResource resource = start(new NetworkResource());

		final InputStream data = new ByteArrayInputStream(new byte[0]);
		final HttpHeaders headers = mock(HttpHeaders.class);
		when(headers.getRequestHeader("user-agent")).thenReturn(null);
		return resource.createNetwork(collection, null, format, null, data, headers);
	}

	private void publish(final Object service, final Map<String, String> properties) {
		published.put(service, properties);
	}

	/** Injects the services as OSGi would, then initializes the resource. */
	private <T extends AbstractResource> T start(final T resource) throws Exception {
		for (final Field field : resource.getClass().getDeclaredFields()) {
			if (services.containsKey(field.getType())) {
				field.setAccessible(true);
				field.set(resource, services.get(field.getType()));
			}
		}
		resource.init(manager);
		return resource;
	}

	private CyServiceRegistrar registrar() {
		final CyServiceRegistrar registrar = mock(CyServiceRegistrar.class);
		when(registrar.getService(any())).thenAnswer(call -> services.get(call.<Class<?>>getArgument(0)));
		when(registrar.getService(any(), eq("(id=clearAllEdgeBendsFactory)")))
				.thenAnswer(call -> services.get(call.<Class<?>>getArgument(0)));
		doAnswer(call -> {
			final Object listener = call.getArgument(0);
			final Class<?> type = call.getArgument(3);
			final Method register = listener.getClass().getMethod(call.getArgument(1), type, Map.class);
			for (final Map.Entry<Object, Map<String, String>> service : published.entrySet()) {
				if (type.isInstance(service.getKey()))
					register.invoke(listener, service.getKey(), service.getValue());
			}
			return null;
		}).when(registrar).registerServiceListener(any(), anyString(), anyString(), any());
		return registrar;
	}

	/** StyleResource looks for a factory with this class name. */
	public static class CytoscapeJsVisualStyleWriterFactory implements VizmapWriterFactory {
		@Override
		public CyWriter createWriter(final OutputStream output, final Set<VisualStyle> styles) {
			final CyWriter writer = mock(CyWriter.class);
			try {
				doAnswer(call -> {
					output.write(("[\"" + styles.iterator().next().getTitle() + "\"]").getBytes());
					return null;
				}).when(writer).run(any());
			} catch (Exception e) {
				throw new IllegalStateException(e);
			}
			return writer;
		}

		@Override
		public org.cytoscape.io.CyFileFilter getFileFilter() {
			return null;
		}
	}
}
