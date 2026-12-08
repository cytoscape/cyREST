package org.cytoscape.rest.internal.resource;

import java.util.Set;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response.Status;

import org.osgi.service.component.annotations.Reference;

import org.cytoscape.model.CyNetwork;
import org.cytoscape.rest.internal.CyRESTConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;


import org.osgi.service.component.annotations.Component;

import static org.cytoscape.rest.internal.resource.NetworkErrorConstants.*;
import org.cytoscape.rest.internal.task.ResourceManager;

@Component(service = NetworkFullResource.class, property = { "osgi.jaxrs.resource=true" })
@Tag(name = CyRESTSwagger.CyRESTSwaggerConfig.NETWORKS_TAG)
@Path("/v1/networks.json")
public class NetworkFullResource extends AbstractResource {

	private static final String RESOURCE_URN = "networks";

	public NetworkFullResource() {
		super();
	}

	@Reference
	protected void init(ResourceManager manager) {
		super.init(manager);
	}

	/*
	public void init(ResourceManager manager) {
		super.init(manager);
	}
	*/

	@Override
	public String getResourceURI() {
		return RESOURCE_URN;
	}
	
	private final static Logger logger = LoggerFactory.getLogger(NetworkFullResource.class);
	
	@Override
	public Logger getResourceLogger() {
		return logger;
	}
	
	@GET
	@Produces(MediaType.APPLICATION_JSON + "; charset=UTF-8")
	@Operation(
			summary=" Get networks in Cytoscape.js JSON format",
			description="Returns a list of all networks as an array of "
					+ "[Cytoscape.js]("+CyRESTConstants.CYTOSCAPE_JS_FILE_FORMAT_LINK+") format entries.\n\n" + NETWORK_QUERY_DESCRIPTION)
	public String getNetworks(
			@Parameter(description=COLUMN_DESCRIPTION, required=false) @QueryParam("column") String column, 
			@Parameter(description=QUERY_STRING_DESCRIPTION, required=false) @QueryParam("query") String query) {
		Set<CyNetwork> networks;
		
		if (column == null && query == null) {
			networks = networkManager.getNetworkSet();
		} else {
			try {
				networks = getNetworksByQuery(INVALID_PARAMETER_ERROR, query, column);
			} catch(WebApplicationException e) {
				throw(e);
			} catch (Exception e) {
				//throw getError("Could not get networks.", e, Response.Status.INTERNAL_SERVER_ERROR);
				throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
						getResourceURI(), 
						INTERNAL_METHOD_ERROR, 
						"Error executing Network query.", 
						getResourceLogger(), e);
			}
		}
		
		return getNetworksAsString(networks);
	}


	private final String getNetworksAsString(final Set<CyNetwork> networks) {
		if (networks.isEmpty()) {
			return "[]";
		}

		final StringBuilder result = new StringBuilder();
		result.append("[");

		for (final CyNetwork network : networks) {
			result.append(getNetworkString(SERVICE_UNAVAILABLE_ERROR, SERIALIZATION_ERROR, network));
			result.append(",");
		}
		String jsonString = result.toString();
		jsonString = jsonString.substring(0, jsonString.length() - 1);

		return jsonString + "]";
	}
}
