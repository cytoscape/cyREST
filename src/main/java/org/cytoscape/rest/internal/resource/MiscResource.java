package org.cytoscape.rest.internal.resource;

import java.util.Properties;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.InternalServerErrorException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.osgi.service.component.annotations.Reference;

import org.cytoscape.property.CyProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.osgi.service.component.annotations.Component;


import org.cytoscape.rest.internal.model.CytoscapeVersionModel;
import org.cytoscape.rest.internal.model.ServerStatusModel;
import org.cytoscape.rest.internal.task.ResourceManager;

/**
 * Resource to provide general status of the Cytoscape REST server. 
 * 
 * 
 * @servicetag Server status
 * 
 */
@Component(service = MiscResource.class, property = { "osgi.jaxrs.resource=true" }, immediate=true)
@Path("/v1")
public class MiscResource extends AbstractResource {
	
	private static final String RESOURCE_URN = "";

	@Reference(target = "(cyPropertyName=cytoscape3.props)")
	CyProperty<Properties> props;

	@Override
  public String getResourceURI() {
    return RESOURCE_URN;
  }
  
	private final static Logger logger = LoggerFactory.getLogger(MiscResource.class);
  
	@Override
  public Logger getResourceLogger() {
    return logger;
	}

	public MiscResource() {
		super();
		logger.debug("MiscResource created");
	}

	@Reference
	protected void init(ResourceManager manager) {
		super.init(manager);
	}

  @GET
  @Path("/")
  @Produces("application/json")
  public ServerStatusModel getStatus() {
    ServerStatusModel output = new ServerStatusModel();
    output.setAllAppsStarted(manager.getAllAppsStartedListener().getAllAppsStarted());
    return output;
  }

	@GET
  @Path("/gc")
  @Produces(MediaType.APPLICATION_JSON)
  public Response runGarbageCollection() {
    Runtime.getRuntime().gc();
    return Response.noContent().build();
  }



	@Path("/version")
	@Produces("application/json")
	@GET
	public CytoscapeVersionModel getCytoscapeVersion() {
		if (props == null) {
			throw new InternalServerErrorException("Could not find CyProperty object.");
		}
		
		final Properties properties = (Properties) props.getProperties();
		final Object versionNumber = properties.get("cytoscape.version.number");
		if (versionNumber != null) {
			return new CytoscapeVersionModel("v1", versionNumber.toString());
			// return "Hello, world";
		} else {
			throw new NotFoundException("Could not find Cytoscape version number property.");
		}
	}

}
