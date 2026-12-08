package org.cytoscape.rest.internal.resource;

import org.cytoscape.rest.internal.task.ResourceManager;

import java.util.ArrayList;
import java.util.List;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;

import org.osgi.service.component.annotations.Reference;

import org.cytoscape.ci.model.CIResponse;
import org.cytoscape.rest.internal.CyRESTConstants;
import org.cytoscape.rest.internal.model.AppModel;
import org.cytoscape.rest.internal.model.CountModel;
import org.cytoscape.rest.internal.task.AutomationAppTracker;

import org.osgi.framework.Bundle;
import org.osgi.service.component.annotations.Component;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Resource to provide the status of installed Cytoscape apps. 
 * 
 * @servicetag Server status
 * 
 */
@Tag(name = CyRESTSwagger.CyRESTSwaggerConfig.APPS_TAG)
@Component(service = AppsResource.class, property = { "osgi.jaxrs.resource=true" })
@Path("/v1/apps")
public class AppsResource extends AbstractResource {
    
  private static final String RESOURCE_URN = "apps";

	public AppsResource() {
		super();
	}

	@Reference
	protected void init(ResourceManager manager) {
		super.init(manager);
	}

	@Override
  public String getResourceURI() {
    return RESOURCE_URN;
  }
  
  private final static Logger logger = LoggerFactory.getLogger(AppsResource.class);
  
	@Override
  public Logger getResourceLogger() {
    return logger;
  }

  @GET
	@Path("/")
  @Produces(MediaType.APPLICATION_JSON + ";charset=utf-8")
  @Operation(summary="Get installed Automation Accessible Cytoscape Apps",
  description="Returns installed Cytoscape Apps that have CyREST accessible Functions or Commands. If the `bundleState` parameter is used, this operation will only return Apps with an OSGi bundle state matching the passed parameter.")
  public List<AppModel> getAppList(
			@Parameter(description=AppModel.OSGI_BUNDLE_STATUS_DESCRIPTION, 
			           content=@Content(
				            schema=@Schema(allowableValues={"1","2","4","8","16","32"})),
								 required=false)
			@QueryParam("bundleState") Integer bundleState) {
    ArrayList<AppModel> list = new ArrayList<AppModel>();
    for (Bundle bundle : manager.getAutomationAppTracker().getAppBundles()) {
      AppModel appModel = new AppModel();
      Object bundleNameObject = bundle.getHeaders().get(CyRESTConstants.BUNDLE_NAME);
      if (bundleNameObject != null) {
        appModel.bundleName = bundleNameObject.toString();
      }
      appModel.bundleSymbolicName = bundle.getSymbolicName();
      appModel.bundleVersion = bundle.getVersion().toString();
      appModel.bundleState = bundle.getState();
      if (bundleState == null || appModel.bundleState == bundleState) {
        list.add(appModel);
      }
    }
    return list;

  }

  @GET
  @Path("/count")
  @Produces(MediaType.APPLICATION_JSON + ";charset=utf-8")
  @Operation(summary="Get the number of Automation Accessible Cytoscape Apps",
  description="Returns the number of installed Cytoscape Apps that have CyREST accessible Functions or Commands.  If the `bundleState` parameter is used, this operation will only count Apps with an OSGi bundle state matching the passed parameter.")
  public CIResponse<CountModel> getAppCount(
			@Parameter(description=AppModel.OSGI_BUNDLE_STATUS_DESCRIPTION, 
			           content=@Content(
				            schema=@Schema(allowableValues={"1","2","4","8","16","32"})),
								 required=false)
			@QueryParam("bundleState") Integer bundleState) {
    long count = 0l;
    for (Bundle bundle : manager.getAutomationAppTracker().getAppBundles()) {
      if (bundleState == null || bundle.getState() == bundleState) {
        count++;
      }
    }
    CountModel data = new CountModel(count);
    return ciResponseFactory.getCIResponse(data);
  }
}

