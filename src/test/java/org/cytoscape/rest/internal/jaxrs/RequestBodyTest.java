package org.cytoscape.rest.internal.jaxrs;

import static org.junit.Assert.assertEquals;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import org.cytoscape.rest.internal.model.CyPropertyModel;
import org.cytoscape.rest.internal.model.CyPropertyValueModel;
import org.cytoscape.rest.internal.model.NetworkSUIDModel;
import org.cytoscape.rest.internal.model.NetworkViewSUIDModel;
import org.glassfish.jersey.internal.MapPropertiesDelegate;
import org.glassfish.jersey.jackson.JacksonFeature;
import org.glassfish.jersey.server.ApplicationHandler;
import org.glassfish.jersey.server.ContainerRequest;
import org.glassfish.jersey.server.ContainerResponse;
import org.junit.Before;
import org.junit.Test;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.MediaType;

/** JSON request bodies, read the way CyREST and the apps using it receive them. */
public class RequestBodyTest {

	/** Takes the same body types as the CyREST endpoints. */
	@Path("body")
	@Consumes(MediaType.APPLICATION_JSON)
	public static class BodyResource {
		@PUT
		@Path("network")
		public String network(NetworkSUIDModel body) {
			return "" + body.networkSUID;
		}

		@PUT
		@Path("view")
		public String view(NetworkViewSUIDModel body) {
			return "" + body.networkViewSUID;
		}

		@PUT
		@Path("property")
		public String property(CyPropertyModel body) {
			return body.key + "=" + body.value;
		}

		@PUT
		@Path("propertyValue")
		public String propertyValue(CyPropertyValueModel body) {
			return body.value;
		}
	}

	private ApplicationHandler handler;

	@Before
	public void setUp() {
		handler = new ApplicationHandler(DynamicServletContainerTest.config(
				new BodyResource(), new JacksonFeature(), new ObjectMapperProvider()));
	}

	private ContainerResponse put(String path, String json) throws Exception {
		final URI base = URI.create("http://localhost/");
		final ContainerRequest request = new ContainerRequest(base, base.resolve("body/" + path), "PUT", null,
				new MapPropertiesDelegate(), null);
		request.header("Content-Type", MediaType.APPLICATION_JSON);
		request.setEntityStream(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
		return handler.apply(request).get(30, TimeUnit.SECONDS);
	}

	private void assertReads(String expected, String path, String json) throws Exception {
		final ContainerResponse response = put(path, json);
		assertEquals(json, 200, response.getStatus());
		assertEquals(json, expected, response.getEntity());
	}

	@Test
	public void readsCurrentNetwork() throws Exception {
		assertReads("123", "network", "{\"networkSUID\": 123}");
	}

	@Test
	public void readsCurrentNetworkView() throws Exception {
		assertReads("456", "view", "{\"networkViewSUID\": 456}");
	}

	/** Worked before the models had a no-argument constructor. */
	@Test
	public void readsBareSUID() throws Exception {
		assertReads("123", "network", "123");
		assertReads("456", "view", "456");
	}

	/** The endpoints answer a missing SUID with their own error. */
	@Test
	public void missingSUIDIsNull() throws Exception {
		assertReads("null", "network", "{}");
		assertReads("null", "view", "{}");
	}

	@Test
	public void ignoresUnknownFields() throws Exception {
		assertReads("123", "network", "{\"networkSUID\": 123, \"extra\": {\"a\": [1]}}");
		assertReads("456", "view", "{\"networkViewSUID\": 456, \"extra\": null}");
		assertReads("k=v", "property", "{\"key\": \"k\", \"value\": \"v\", \"extra\": 1}");
		assertReads("v", "propertyValue", "{\"key\": \"k\", \"value\": \"v\"}");
	}

	@Test
	public void stillRejectsInvalidBodies() throws Exception {
		assertEquals(400, put("network", "{\"networkSUID\": \"abc\"}").getStatus());
		assertEquals(400, put("network", "{\"networkSUID\": ").getStatus());
	}
}
