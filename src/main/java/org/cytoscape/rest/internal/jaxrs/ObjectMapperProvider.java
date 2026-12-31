package org.cytoscape.rest.internal.jaxrs;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import jakarta.ws.rs.ext.ContextResolver;
import jakarta.ws.rs.ext.Provider;

/**
 * The Jackson mapper Jersey uses for JSON requests and responses. cyREST, and apps using its
 * CIResponseFactory, send an empty {@code new Object()} as the data of a response
 * with no data, which must serialize as {} instead of failing: otherwise every
 * error response (a 404 for a missing network, say) turns into an HTML 500.
 * <p>
 * Unknown fields in a request are ignored, as they were when Gson read the requests
 * (CyREST 3): clients may send more than an endpoint needs.
 */
@Provider
public class ObjectMapperProvider implements ContextResolver<ObjectMapper> {

	private final ObjectMapper mapper = new ObjectMapper()
			.disable(SerializationFeature.FAIL_ON_EMPTY_BEANS)
			.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

	@Override
	public ObjectMapper getContext(Class<?> type) {
		return mapper;
	}
}
