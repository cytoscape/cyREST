package org.cytoscape.rest.internal.resource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.osgi.service.component.annotations.Reference;

import org.cytoscape.ci.model.CIResponse;
import org.cytoscape.io.write.CyNetworkViewWriterFactory;
import org.cytoscape.io.write.CyWriter;
import org.cytoscape.io.write.PresentationWriterFactory;
import org.cytoscape.model.CyEdge;
import org.cytoscape.model.CyIdentifiable;
import org.cytoscape.model.CyNetwork;
import org.cytoscape.model.CyNode;
import org.cytoscape.rest.internal.CyNetworkViewWriterFactoryManager;
import org.cytoscape.rest.internal.CyRESTConstants;
import org.cytoscape.rest.internal.GraphicsWriterManager;
import org.cytoscape.rest.internal.datamapper.VisualStyleMapper;
import org.cytoscape.rest.internal.model.CountModel;
import org.cytoscape.rest.internal.model.ModelConstants;
import org.cytoscape.rest.internal.model.NetworkViewSUIDModel;
import org.cytoscape.rest.internal.model.ObjectVisualPropertyValueModel;
import org.cytoscape.rest.internal.model.VisualPropertyValueModel;
import org.cytoscape.rest.internal.model.VisualStyleModel;
import org.cytoscape.rest.internal.serializer.VisualStyleSerializer;
import org.cytoscape.rest.internal.task.HeadlessTaskMonitor;
import org.cytoscape.rest.internal.task.ResourceManager;
import org.cytoscape.task.write.ExportNetworkViewTaskFactory;
import org.cytoscape.view.model.CyNetworkView;
import org.cytoscape.view.model.CyNetworkViewFactory;
import org.cytoscape.view.model.View;
import org.cytoscape.view.model.VisualLexicon;
import org.cytoscape.view.model.VisualProperty;
import org.cytoscape.view.presentation.RenderingEngine;
import org.cytoscape.view.presentation.RenderingEngineManager;
import org.cytoscape.view.presentation.property.BasicVisualLexicon;
import org.cytoscape.view.vizmap.VisualMappingManager;
import org.cytoscape.view.vizmap.VisualStyle;
import org.cytoscape.work.Task;
import org.cytoscape.work.TaskIterator;
import org.cytoscape.work.util.BoundedDouble;
import org.osgi.service.component.annotations.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.Parameters;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * REST API for Network View objects.
 * 
 * TODO: add custom view information section
 * 
 */
@Tag(name = CyRESTSwagger.CyRESTSwaggerConfig.NETWORK_VIEWS_TAG)
@Component(service = NetworkViewResource.class, property = { "osgi.jaxrs.resource=true" })
@Path("/v1/networks/{networkId}/views")
public class NetworkViewResource extends AbstractResource {

	// Filter rendering engine by ID.
	private static final String DING_ID = "org.cytoscape.ding";

	//private static final String DEF_WIDTH = "600";
	private static final String DEF_HEIGHT = "600";

	static final String RESOURCE_URN = "networks:views";

	@Override
	public String getResourceURI() {
		return RESOURCE_URN;
	}

	private final static Logger logger = LoggerFactory.getLogger(NetworkViewResource.class);

	@Override
	public Logger getResourceLogger() {
		return logger;
	}

	static final int NETWORK_NOT_FOUND_ERROR = 1;
	static final int NETWORK_VIEW_NOT_FOUND_ERROR = 2;
	static final int OBJECT_TYPE_NOT_FOUND_ERROR = 3;
	static final int OBJECT_VIEW_NOT_FOUND_ERROR = 4;
	
	static final int INVALID_PARAMETER_ERROR = 5;
	static final int NO_VIEWS_FOR_NETWORK_ERROR = 6;
	static final int NO_VISUAL_LEXICON_ERROR = 7;
	static final int SERIALIZATION_ERROR = 8;
	public static final int INTERNAL_METHOD_ERROR = 9;
	public static final int CX_SERVICE_UNAVAILABLE_ERROR = 10;
	public static final int VISUAL_PROPERTY_DOES_NOT_EXIST_ERROR = 11;

	private static final String FIRST_VIEWS_NOTE = "Cytoscape can have multiple views per network model, but this feature is not exposed in the Cytoscape GUI. GUI access is limited to the first available view only.";

	private static final String VIEW_FILE_PARAMETER_NOTES = "The format of the file written is defined by the file extension.\n\n"  
			+ "| Extension   | Details    |\n"
			+ "| ----------- | -----------|\n"
			+ "| .cys        | Cytoscape Style format |\n"
			+ "| .xml/.xgmml | [XGMML]("+CyRESTConstants.XGMML_FILE_FORMAT_LINK+") format |\n"
			+ "| .nnf        | [NNF]("+CyRESTConstants.NNF_FILE_FORMAT_LINK+") format |\n"
			+ "| .sif        | [SIF]("+CyRESTConstants.SIF_FILE_FORMAT_LINK+") format |\n"
			+ "| .cyjs       | [Cytoscape.js]("+CyRESTConstants.CYTOSCAPE_JS_FILE_FORMAT_LINK+") format |\n";

	private static final String VIEW_FILE_OPERATION_NOTES = "If the `file` parameter is left unspecified, the response will contain data in [Cytoscape.js]("+ CyRESTConstants.CYTOSCAPE_JS_FILE_FORMAT_LINK +") format.\n\n"
			+ "If the `file` parameter is specified, the Network View will be written to a file, and the response will contain the location of the file in the following format:\n\n"
			+ "```\n\n"
			+ "{\n" 
			+ "  \"file\": \"/media/HD1/myFiles/networkView.sif\"\n" 
			+ "}\n"
			+ "```\n\n"
			+ "The format of the output file is defined by the extension of the `file` parameter.";

	private static final String BYPASS_NOTES = "Note that this sets the Visual Properties temporarily unless the `bypass` parameter is set to `true`. If the `bypass` parameter is set to `true`, the Visual Style will be overridden by these Visual Property values. If the `bypass` parameter is not used or is set to `false`, any Visual Properties set will return "
			+ "to those defined in the Visual Style if the Network View is updated.\n";

	@Reference
	private RenderingEngineManager renderingEngineManager;

	private GraphicsWriterManager graphicsWriterManager;

	@Reference
	private CyNetworkViewFactory networkViewFactory;

	private ExportNetworkViewTaskFactory exportNetworkViewTaskFactory;

	private VisualStyleMapper styleMapper;
	private VisualStyleSerializer styleSerializer;

	private VisualLexicon lexicon;
	private Collection<VisualProperty<?>> nodeLexicon;
	private Collection<VisualProperty<?>> edgeLexicon;
	private Collection<VisualProperty<?>> networkLexicon;

	public NetworkViewResource() {
		super();
	}

	@Reference
	protected void init(ResourceManager manager) {
		super.init(manager);
		styleMapper = new VisualStyleMapper();
		styleSerializer = new VisualStyleSerializer();

		// We're the only user of GraphicsWriterManaer, so lets just do this here
		graphicsWriterManager = new GraphicsWriterManager();
    manager.registerServiceListener(graphicsWriterManager, "addFactory", "removeFactory", PresentationWriterFactory.class);
	}

	/*
	public void init(final ResourceManager manager) {
		super.init(manager);
		styleMapper = new VisualStyleMapper();
		styleSerializer = new VisualStyleSerializer();
		renderingEngineManager = manager.getService(RenderingEngineManager.class);
		networkViewFactory = manager.getService(CyNetworkViewFactory.class);

		// We're the only user of GraphicsWriterManaer, so lets just do this here
		graphicsWriterManager = new GraphicsWriterManager();
    manager.registerServiceListener(graphicsWriterManager, "addFactory", "removeFactory", PresentationWriterFactory.class);
	}
	*/

	private final void initLexicon() {
		// Prepare lexicon
		this.lexicon = getLexicon(NO_VISUAL_LEXICON_ERROR);
		nodeLexicon = lexicon.getAllDescendants(BasicVisualLexicon.NODE);
		edgeLexicon = lexicon.getAllDescendants(BasicVisualLexicon.EDGE);
		networkLexicon = lexicon.getAllDescendants(BasicVisualLexicon.NETWORK).stream()
				.filter(vp->vp.getIdString().startsWith("NETWORK")).collect(Collectors.toSet());

	}

	@POST

	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Create a new Network View",
	description="Creates a new Network View for the Network specified by the `networkId` parameter.")
	@ApiResponses(value = { 
			@ApiResponse(responseCode = "201", description = "Network View SUID", 
			             content = { @Content(schema = @Schema(implementation=NetworkViewSUIDModel.class))}),
	})
	public Response createNetworkView(@Parameter(description="SUID of the Network", required=true) @PathParam("networkId") Long networkId) {
		final CyNetwork network = getCyNetwork(NETWORK_NOT_FOUND_ERROR, networkId);
		final CyNetworkView view = networkViewFactory.createNetworkView(network);
		networkViewManager.addNetworkView(view);
		return Response.status(Response.Status.CREATED).entity(new NetworkViewSUIDModel(view.getSUID())).build();
	}

	@GET
	@Path("/count")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get number of views for the given network model",
	description="Returns a count of the Network Views available for the Network specified by the `networkId` parameter.\n\n" + FIRST_VIEWS_NOTE)
	@ApiResponses(value = { 
			@ApiResponse(responseCode = "200", description = "Network View SUID", 
			             content = { @Content(schema = @Schema(implementation=CountModel.class))}),
	})
	public String getNetworkViewCount(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId) {
		return getNumberObjectString(SERIALIZATION_ERROR, JsonTags.COUNT, networkViewManager.getNetworkViews(getCyNetwork(NETWORK_NOT_FOUND_ERROR, networkId)).size());
	}


	@DELETE

	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Delete all Network Views", description="Deletes all Network Views available in the Network specified by the `networkId` parameter. " + FIRST_VIEWS_NOTE + "\n\n")
	public Response deleteAllNetworkViews(
			@Parameter(description="SUID of the Network", required=true) @PathParam("networkId") Long networkId) {
		try {
			final Collection<CyNetworkView> views = this.networkViewManager.getNetworkViews(getCyNetwork(NETWORK_NOT_FOUND_ERROR, networkId));
			final Set<CyNetworkView> toBeDestroyed = new HashSet<>(views);
			for (final CyNetworkView view : toBeDestroyed) {
				networkViewManager.destroyNetworkView(view);
			}

			return Response.ok().build();
		} catch (Exception e) {
			//throw getError("Could not delete network views for network with SUID: " + networkId, e,
			//		Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					INTERNAL_METHOD_ERROR, 
					"Could not delete network views for network with SUID: " + networkId, 
					getResourceLogger(), e);
		}
	}

	@GET
	@Path("/first")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get the first Network View (as JSON or a file)",
	description="This returns the first view of the network. " + FIRST_VIEWS_NOTE + "\n\n"
			+ VIEW_FILE_OPERATION_NOTES)
	public Response getFirstNetworkView(
			@Parameter(description="SUID of the Network" )@PathParam("networkId") Long networkId, 
			@Parameter(description="A path to a file relative to the current directory. " + VIEW_FILE_PARAMETER_NOTES, required=false)@QueryParam("file") String file) {
		final Collection<CyNetworkView> views = this.getCyNetworkViews(NETWORK_NOT_FOUND_ERROR, NO_VIEWS_FOR_NETWORK_ERROR, networkId);
		final CyNetworkView view = views.iterator().next();
		return getNetworkView(networkId, view.getSUID(), file);
	}

	@DELETE
	@Path("/first")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Delete the first available view",
	description="Deletes the first available Network View for the Network specified by the `networkId` parameter. "  + FIRST_VIEWS_NOTE)
	public Response deleteFirstNetworkView(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId) {
		final Collection<CyNetworkView> views = this.getCyNetworkViews(NETWORK_NOT_FOUND_ERROR, NO_VIEWS_FOR_NETWORK_ERROR, networkId);
		if (views.isEmpty() == false) {
			networkViewManager.destroyNetworkView(views.iterator().next());
		}

		return Response.ok().build();
	}


	@GET
	@Path("/{viewId}")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get a Network View (as JSON or a file)", 
	description="Gets the Network View specified by the `viewId` and `networkId` parameters.\n\n"
			+ VIEW_FILE_OPERATION_NOTES
			)
	public Response getNetworkView(
			@Parameter(description="SUID of the Network", required=true) @PathParam("networkId") Long networkId, 
			@Parameter(description="SUID of the Network View", required=true) @PathParam("viewId") Long viewId,
			@Parameter(description="A path to a file relative to the current directory. " + VIEW_FILE_PARAMETER_NOTES, required=false) @QueryParam("file") String file) {
		final Collection<CyNetworkView> views = this.getCyNetworkViews(NETWORK_NOT_FOUND_ERROR, NO_VIEWS_FOR_NETWORK_ERROR, networkId);

		CyNetworkView targetView = null;
		for (final CyNetworkView view : views) {
			final Long vid = view.getSUID();
			if (vid.equals(viewId)) {
				targetView = view;
				break;
			}
		}

		if(targetView == null) {
			return Response.ok("{}").build();
		} else {
			if(file != null) {
				return Response.ok(writeNetworkFile(file, targetView)).build();
			} else {
				return Response.ok(getNetworkViewString(targetView)).build();
			}
		}
	}

	@GET
	@Path("/{viewId}.cx")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary = "Get a Network View in CX format", 
	description="Returns the Network View specified by the `viewId` and `networkId` parameters "
			+ "in [CX format]("+CyRESTConstants.CX_FILE_FORMAT_LINK+")")
	public Response getNetworkViewAsCx(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId, 
			@Parameter(description="SUID of the Network View") @PathParam("viewId") Long viewId,
			@Parameter(hidden=true, description="File (unused)") @QueryParam("file") String file,
			@Parameter(description="CX version, either '1' or '2'") @DefaultValue("1") @QueryParam("version") String cxVersion ) throws Exception {
		final Collection<CyNetworkView> views = this.getCyNetworkViews(NETWORK_NOT_FOUND_ERROR, NO_VIEWS_FOR_NETWORK_ERROR, networkId);

		CyNetworkView targetView = null;
		for (final CyNetworkView view : views) {
			final Long vid = view.getSUID();
			if (vid.equals(viewId)) {
				targetView = view;
				break;
			}
		}
	
		boolean isCX2 = cxVersion.equals("2");
		
		if(targetView == null) {
			//FIXME This should likely be an error.
			return Response.ok("{}").build();
		} 
		
		CyNetworkViewWriterFactory cxWriterFactory = 
					manager.getViewWriterFactoryManager().getFactory(
							( isCX2 ? CyNetworkViewWriterFactoryManager.CX2_WRITER_ID:
							CyNetworkViewWriterFactoryManager.CX_WRITER_ID));
		if(cxWriterFactory == null) {
				//throw getError("CX writer is not supported.  Please install CX Support App to use this API.", 
				//		new RuntimeException(), Status.NOT_IMPLEMENTED);
				throw this.getCIWebApplicationException(Status.SERVICE_UNAVAILABLE.getStatusCode(), 
						getResourceURI(), 
						CX_SERVICE_UNAVAILABLE_ERROR, 
						"CX writer is not available.  Please install CX Support App to use this API.", 
						getResourceLogger(), null);
		}
		
		PipedInputStream pin = new PipedInputStream();
		PipedOutputStream out;
		
		try {
			out = new PipedOutputStream(pin);
		} catch (IOException e) {
			try {
				pin.close();
			} catch (IOException e1) {
				e1.printStackTrace();
			}
			throw new Exception("IOExcetion when creating the piped output stream: "+ e.getMessage());
		}
		
		new CXWriterThread(out, targetView, cxWriterFactory).start();
		return 	Response.ok().entity(pin).build();
		//return Response.ok(getNetworkViewStringAsCX(targetView, cxWriterFactory)).build();
		
	}

	private class CXWriterThread extends Thread {
		
		private OutputStream out;
		private CyNetworkView targetView;
		private CyNetworkViewWriterFactory cxWriterFactory;
		
		public CXWriterThread (OutputStream out, CyNetworkView targetView, CyNetworkViewWriterFactory cxWriterFactory) {
			this.out = out;
			this.targetView = targetView;
			this.cxWriterFactory = cxWriterFactory;
		}
		
		@Override
		public void run() {
			CyWriter writer = cxWriterFactory.createWriter(out, targetView);
			try {
				writer.run(null);
			} catch (Exception e) {
				//TODO: handle error properly
				e.printStackTrace();
			}
		}	
	}
	
	private final Map<String, String> writeNetworkFile(String file, CyNetworkView view) {
		File networkFile = null;
		try {
			networkFile = new File(file);
			TaskIterator itr = exportNetworkViewTaskFactory.createTaskIterator(view, networkFile);
			while(itr.hasNext()) {
				final Task task = itr.next();
				task.run(new HeadlessTaskMonitor());
			}
		} catch (Exception e) {
			e.printStackTrace();
			//throw getError("Could not save network file.", e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					RESOURCE_URN, 
					INTERNAL_METHOD_ERROR, 
					"Could not save network file.", 
					logger, e);
		}

		final Map<String, String> message = new HashMap<>();
		message.put("file", networkFile.getAbsolutePath());
		return message;
	}

	@GET

	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get all Network Views", description="Returns an array of all network views belonging to the network specified by the `networkId` paramter. The response is a list of Network SUIDs.")
	@ApiResponses(value = { 
			@ApiResponse(responseCode = "200", description = "An array of Network View SUIDs", 
		             content = { 
										@Content( array = @ArraySchema(
										    schema = @Schema(implementation = Long.class)))
								 })
	})
	public Collection<Long> getAllNetworkViews(
			@Parameter(description="SUID of the Network", required=true) @PathParam("networkId") Long networkId) {
		final Collection<CyNetworkView> views = this.getCyNetworkViews(NETWORK_NOT_FOUND_ERROR, NO_VIEWS_FOR_NETWORK_ERROR, networkId);
		final Collection<Long> suids = new HashSet<>();

		for (final CyNetworkView view : views) {
			final Long viewId = view.getSUID();
			suids.add(viewId);
		}
		return suids;
	}

	private final String getNetworkViewString(final CyNetworkView networkView) {
		final ByteArrayOutputStream stream = new ByteArrayOutputStream();
		CyNetworkViewWriterFactory cytoscapeJsWtrFactory = manager.getViewWriterFactory();
		CyWriter writer = cytoscapeJsWtrFactory.createWriter(stream, networkView);
		String jsonString = null;
		try {
			writer.run(null);
			jsonString = stream.toString("UTF-8");
			stream.close();
		} catch (Exception e) {
			e.printStackTrace();
		}
		return jsonString;
	}

	private final static String getNetworkViewStringAsCX(final CyNetworkView networkView,
			CyNetworkViewWriterFactory cxWriterFactory) {
		/*final CyNetworkViewWriterFactory cxWriterFactory = 
				viewWriterFactoryManager.getFactory(CyNetworkViewWriterFactoryManager.CX_WRITER_ID);*/

		final ByteArrayOutputStream stream = new ByteArrayOutputStream();
		CyWriter writer = cxWriterFactory.createWriter(stream, networkView);
		String jsonString = null;
		try {
			writer.run(null);
			jsonString = stream.toString("UTF-8");
			stream.close();
		} catch (Exception e) {
			e.printStackTrace();
		}
		return jsonString;
	}

	@GET
	@Path("/first.png")
	@Produces({"image/png", "application/json"})
	@Operation(summary="Get PNG image of the first available network view", description="Returns a PNG image of the first available Network View for the Network specified by the `networkId` parameter.\n\nSetting the `h` or `w` parameter will resize the image. Only one of these parameters can be used at a time; the remaining dimension of the image will be calculated automatically. Using both will result in an error.\n\n Default size is 600 px.\n\n")
	@ApiResponses(value = { 
			@ApiResponse(responseCode = "200", description = "PNG image stream."),
	})
	public Response getFirstImageAsPng(
			@Parameter(required=true, description="SUID of the Network") @PathParam("networkId") Long networkId,
			@Parameter(required=false, description="Width of the image.") @QueryParam("w") Integer width,
			@Parameter(required=false, description="Height of the image.") @QueryParam("h") Integer height
			) {
		if (width != null && height != null) {
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					RESOURCE_URN, 
					INVALID_PARAMETER_ERROR, 
					"Height and Width are both non-null. Use only one of these parameters.", 
					logger, null);
		}
		else if (width == null && height == null) {
			height = 600;
		}
		return getImage("png", networkId, height, width);
	}

	@GET
	@Path("/first.svg")
	@Produces("image/svg+xml")
	@Operation(summary="Get SVG image of the first available network view", description="Returns an SVG image of the first available Network View for the Network specified by the `networkId` parameter.\n\nDefault size is 600 px")
	@ApiResponses(value = { 
			@ApiResponse(responseCode = "200", description = "SVG image stream."),
	})
	public Response getFirstImageAsSvg(
			@Parameter(required=true, description="SUID of the Network") @PathParam("networkId") Long networkId,
			@Parameter(hidden=true, required=false, description="Height of the image. Width is set automatically") @DefaultValue(DEF_HEIGHT) @QueryParam("h") int height
			) {

		return getImage("svg", networkId, height);
	}

	@GET
	@Path("/first.pdf")
	@Produces("image/pdf")
	@Operation(summary="Get PDF image of the first available network view", description="Returns a PDF of the first available Network View for the Network specified by the `networkId` parameter.\n\nDefault size is 600 px")
	@ApiResponses(value = { 
			@ApiResponse(responseCode = "200", description = "PDF image stream."),
	})
	public Response getFirstImageAsPdf(
			@Parameter(required=true, description="SUID of the Network") @PathParam("networkId") Long networkId,
			@Parameter(hidden=true, required=false, description="Height of the image. Width is set automatically") @DefaultValue(DEF_HEIGHT) @QueryParam("h") int height
			) {
		return getImage("pdf", networkId, height);
	}

	private final Response getImage(String fileType, Long networkId, int height) {
		return getImage(fileType, networkId, height, height);
	}

	private final Response getImage(String fileType, Long networkId, Integer height, Integer width) {
		final Collection<CyNetworkView> views = this.getCyNetworkViews(NETWORK_NOT_FOUND_ERROR, NO_VIEWS_FOR_NETWORK_ERROR, networkId); 
		if (views.isEmpty()) {
			//throw getError("Could not create image.", new NotFoundException("Could not find view for the network: " + networkId),
			//		Response.Status.NOT_FOUND);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					getResourceURI(), 
					NO_VIEWS_FOR_NETWORK_ERROR, 
					"Could not create image. No views available for network with SUID: " + networkId, 
					getResourceLogger(), null);
		}

		final PresentationWriterFactory factory = graphicsWriterManager.getFactory(fileType);
		final CyNetworkView view = views.iterator().next();

		return imageGenerator(fileType, factory, view, width, height);
	}

	@GET
	@Path("/{viewId}.png")
	@Produces({"image/png", "application/json"})
	@Operation(summary="Get PNG image of a network view", 
		description="Returns a PNG image of the Network View specified by the `viewId` and `networkId` parameters.\n\nSetting the `h` or `w` parameter will resize the image. Only one of these parameters can be used at a time; the remaining dimension of the image will be calculated automatically. Using both will result in an error.\n\n Default size is 600 px.\n\n ")
	@ApiResponses(value = { 
			@ApiResponse(responseCode = "200", description = "PNG image stream."),
	})
	public Response getImageAsPng(
			@Parameter(required=true, description="SUID of the Network") @PathParam("networkId") Long networkId,
			@Parameter(required=true, description="SUID of the Network View") @PathParam("viewId") Long viewId,
			@Parameter(required=false, description="Width of the image.")  @QueryParam("w") Integer width,
			@Parameter(required=false, description="Height of the image.") @QueryParam("h") Integer height
			) {
		if (width != null && height != null) {
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					RESOURCE_URN, 
					INVALID_PARAMETER_ERROR, 
					"Height and Width are both non-null. Use only one of these parameters.", 
					logger, null);
		}
		else if (width == null && height == null) {
			height = 600;
		}

		return getImageForView("png", networkId, viewId, height, width);
	}

	@GET
	@Path("/{viewId}.svg")
	@Produces("image/svg+xml")
	@Operation(summary="Get SVG image of a network view",  description="Returns an SVG image of the Network View specified by the `viewId` and `networkId` parameters.\n\nDefault size is 600 px.")
	@ApiResponses(value = { 
			@ApiResponse(responseCode = "200", description = "SVG image stream."),
	})
	public Response getImageAsSvg(
			@Parameter(required=true, description="SUID of the Network") @PathParam("networkId") Long networkId,
			@Parameter(required=true, description="SUID of the Network View") @PathParam("viewId") Long viewId,
			@Parameter(hidden=true, required=false, description="Height of the image. Width is set automatically") @DefaultValue(DEF_HEIGHT) @QueryParam("h") int height
			) {
		return getImageForView("svg", networkId, viewId, height);
	}

	@GET
	@Path("/{viewId}.pdf")
	@Produces("image/pdf")
	@Operation(summary="Get PDF image of a network view", description="Returns a PDF of the Network View specified by the `viewId` and `networkId` parameters.\n\nDefault size is 500 px.")
	@ApiResponses(value = { 
			@ApiResponse(responseCode = "200", description = "PDF image stream."),
	})
	public Response getImageAsPdf(
			@Parameter(required=true, description="SUID of the Network") @PathParam("networkId") Long networkId,
			@Parameter(required=true, description="SUID of the Network View") @PathParam("viewId") Long viewId
			) {
		return getImageForView("pdf", networkId, viewId, 500);
	}

	private Response getImageForView(String fileType, Long networkId, Long viewId, Integer height, Integer width) {
		final Collection<CyNetworkView> views = this.getCyNetworkViews(NETWORK_NOT_FOUND_ERROR, NO_VIEWS_FOR_NETWORK_ERROR, networkId);
		for (final CyNetworkView view : views) {
			final Long vid = view.getSUID();
			if (vid.equals(viewId)) {
				return getImage(fileType, networkId, height, width);
			}
		}
		//throw new NotFoundException("Could not find view for the network: " + networkId);
		throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
				RESOURCE_URN, 
				NETWORK_VIEW_NOT_FOUND_ERROR, 
				"Could not find view for the network: " + networkId, 
				logger, null);

	}

	private Response getImageForView(String fileType, Long networkId, Long viewId, Integer height) {
		final Collection<CyNetworkView> views = this.getCyNetworkViews(NETWORK_NOT_FOUND_ERROR, NO_VIEWS_FOR_NETWORK_ERROR, networkId);
		for (final CyNetworkView view : views) {
			final Long vid = view.getSUID();
			if (vid.equals(viewId)) {
				return getImage(fileType, networkId, height);
			}
		}

		//throw new NotFoundException("Could not find view for the network: " + networkId);
		throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
				RESOURCE_URN, 
				NETWORK_VIEW_NOT_FOUND_ERROR, 
				"Could not find view for the network: " + networkId, 
				logger, null);
	}

	private final Response imageGenerator(final String fileType, PresentationWriterFactory factory, 
			final CyNetworkView view, Integer width, Integer height) {
		Collection<RenderingEngine<?>> re = renderingEngineManager.getRenderingEngines(view);
		final int maxRetries = 20;
		final int sleepTime = 100;
		try {
			for (int retry = 0; re.isEmpty() && retry < maxRetries; retry++) {
				Thread.sleep(sleepTime);
				re = renderingEngineManager.getRenderingEngines(view);
			}
		} catch (InterruptedException e) {	
			//throw getError("Image generation interrupted", e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					INTERNAL_METHOD_ERROR, 
					"Image generation interrupted", 
					getResourceLogger(), e);
		}
		if (re.isEmpty()) {
			throw new IllegalArgumentException("No rendering engine for {\"network\":" + view.getModel().getSUID() +", \"view\":" + view.getSUID() + "}");
		}
		try {
			RenderingEngine<?> engine = null;

			for (RenderingEngine<?> r : re) {
				if (r.getRendererId().equals(DING_ID)) {
					engine = r;
					break;
				}
			}
			if (engine == null) {
				//throw getError("No DING rendering engine available", new Exception(), Response.Status.INTERNAL_SERVER_ERROR);
				throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
						getResourceURI(), 
						INTERNAL_METHOD_ERROR, 
						"No DING rendering engine available", 
						getResourceLogger(), null);
			}

			final ByteArrayOutputStream baos = new ByteArrayOutputStream();

			final CyWriter writer = factory.createWriter(baos, engine);

			if (fileType.equals("png")) {
				// FIXME !!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!
				// This is a hack to set properties...
				// TODO: Are there cleaner way to access these props?

				final Object zl = writer.getClass().getMethod("getZoom").invoke(writer);
				final BoundedDouble bound = (BoundedDouble)zl;

				// Set large upper bound for generating large PNG.
				bound.setBounds(bound.getLowerBound(), 15000.0);

				try {
					// This is for 3.4 and below
					if (height != null) {
						writer.getClass().getMethod("setHeightInPixels", int.class).invoke(writer, height);
					}
					else if (width != null) {
						writer.getClass().getMethod("setWidthInPixels", int.class).invoke(writer, width);
					}
				} catch(Exception e) {
					// For 3.5+					
					try {
						Object units = writer.getClass().getMethod("getUnits").invoke(writer);
						final Method method = units.getClass().getMethod("setSelectedValue", Object.class);
						method.invoke(units, "pixels");
						if (height != null) {
							final Double doubleHeight = ((Integer)height).doubleValue();
							writer.getClass().getMethod("setHeight", Double.class).invoke(writer, doubleHeight);
						} else if (width != null) {
							final Double doubleWidth = ((Integer)width).doubleValue();
							writer.getClass().getMethod("setWidth", Double.class).invoke(writer, doubleWidth);
						}
					} catch(Exception e2) {
						e2.printStackTrace();
					}
				}
			}
			writer.run(new HeadlessTaskMonitor());

			final byte[] imageData = baos.toByteArray();
			return Response.ok(new ByteArrayInputStream(imageData)).build();
		} catch (Exception e) {
			e.printStackTrace();
			//throw getError("Could not create image.", e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					INTERNAL_METHOD_ERROR, 
					"Could not create image.", 
					getResourceLogger(), e);
		}
	}

	private void setVisualProperty(CyNetworkView networkView, String objectType, long objectId, JsonNode viewNode, boolean bypass) {

		if(viewNode == null) {
			return;
		}

		// This error throw is left over from a previous implementation, and persists to ensure backward compatibility. 
		if (objectType == null || (!objectType.equals("nodes") && !objectType.equals("edges"))) {
			//throw getError("Method not supported.",
			//		new IllegalStateException(),
			//		Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(),  
					RESOURCE_URN,  
					OBJECT_TYPE_NOT_FOUND_ERROR,  
					"Object type not recognized:" + objectType,  
					logger, null); 
		}

		View<? extends CyIdentifiable> view = getObjectView(networkView, objectType, objectId);

		if (view == null) {
			//throw getError("Could not find view.",
			//		new IllegalArgumentException(),
			//		Response.Status.NOT_FOUND);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(),  
					RESOURCE_URN,  
					OBJECT_VIEW_NOT_FOUND_ERROR,  
					"Could not find view for object: " + objectId,  
					logger, null); 
		}
		styleMapper.updateView(view, viewNode, getLexicon(NO_VISUAL_LEXICON_ERROR), bypass);
	}

	@PUT
	@Path("/{viewId}/{objectType}")
	@Consumes(MediaType.APPLICATION_JSON)
	@Operation(summary="Update multiple node/edge Visual Properties at once",
	description="Updates multiple node or edge Visual Properties as defined by the `objectType` "
			+ "parameter, in the Network View specified by the `viewId` and `networkId` "
			+ "parameters.\n\nExamples of Visual Properties:\n\n" 
			+ ModelConstants.NODE_VISUAL_PROPERTY_EXAMPLES + "\n" 
			+ ModelConstants.EDGE_VISUAL_PROPERTY_EXAMPLES + "\n\n"
			+ ModelConstants.VISUAL_PROPERTIES_REFERENCES +"\n\n"
			+ BYPASS_NOTES
			)
	@RequestBody(description="A list of Objects with Visual Properties.", required=true, content = 
							 @Content(schema=@Schema(implementation=ObjectVisualPropertyValueModel.class)))
	public Response updateViews(
			@Parameter(description="SUID of the Network", required=true) @PathParam("networkId") Long networkId,
			@Parameter(description="SUID of the Network View", required=true) @PathParam("viewId") Long viewId,
			@Parameter(description="Type of Object", content=@Content(
				schema=@Schema(allowableValues={"nodes","edges"}))) @PathParam("objectType") String objectType,
			@Parameter(description="Bypass the Visual Style with these Visual Properties", schema=@Schema(defaultValue="false")) @QueryParam("bypass") Boolean bypass,
			@Parameter(hidden=true) final InputStream is
			) {

		final CyNetworkView networkView = getView(networkId, viewId);

		final ObjectMapper objMapper = new ObjectMapper();

		if (bypass == null) {
			bypass = false;
		}

		try {
			// This should be an JSON array.
			final JsonNode rootNode = objMapper.readValue(is, JsonNode.class);

			for (JsonNode entry : rootNode) {
				final Long objectId = entry.get(CyIdentifiable.SUID).asLong();
				final JsonNode viewNode = entry.get("view");
				if(objectId == null) {
					continue;
				}
				setVisualProperty(networkView, objectType, objectId, viewNode, bypass);
			}

			// Repaint
			networkView.updateView();
		} catch (Exception e) {
			//throw getError(
			//		"Could not parse the input JSON for updating view because: "
			//				+ e.getMessage(), e,
			//				Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					RESOURCE_URN, 
					INVALID_PARAMETER_ERROR, 
					"Could not parse the input JSON for updating view because: " + e.getMessage(), 
					logger, e);
		}
		return Response.ok().build();
	}

	@PUT
	@Path("/{viewId}/{objectType}/{objectId}")
	@Consumes(MediaType.APPLICATION_JSON)
	@Operation(summary="Update the Visual Properties of an Object",
	description="Updates the Visual Properties in the object specified by the `objectId` and "
			+ "`objectType` parameters in the Network View specified by the `viewId` and "
			+ "`networkId` parameters.\n\nExamples of Visual Properties:\n\n" 
			+ ModelConstants.NODE_VISUAL_PROPERTY_EXAMPLE + "\n" 
			+ ModelConstants.EDGE_VISUAL_PROPERTY_EXAMPLE + "\n" 
			+ ModelConstants.NETWORK_VISUAL_PROPERTY_EXAMPLE + "\n\n"
			+ ModelConstants.VISUAL_PROPERTIES_REFERENCES +"\n\n"
			+ BYPASS_NOTES
			)
	@RequestBody(description="A list of Visual Properties and their values.", required=true, content = 
							 @Content(schema=@Schema(type = "array", implementation=VisualPropertyValueModel.class)))
	public Response updateView(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId, 
			@Parameter(description="SUID of the Network View") @PathParam("viewId") Long viewId,
			@Parameter(description="Type of Object", content=@Content(
				schema=@Schema(allowableValues={"nodes","edges", "network"}))) @PathParam("objectType") String objectType,
			@Parameter(description="SUID of the Object") @PathParam("objectId") Long objectId,
			@Parameter(description="Bypass the Visual Style with these Visual Properties", schema=@Schema(defaultValue="true")) @QueryParam("bypass") Boolean bypass,
			@Parameter(hidden=true) final InputStream is) {

		final CyNetworkView networkView = getView(networkId, viewId);

		View<? extends CyIdentifiable> view = getObjectView(networkView, objectType, objectId);
		/* This section is never reached due to /{viewId}/network/{visualProperty} existing as another endpoint.
		else if(objectType.equals("network")) {
			view = networkView;
		}*/

		if(view == null) {
			//throw getError("Could not find view.", new IllegalArgumentException(), Response.Status.NOT_FOUND);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					RESOURCE_URN, 
					OBJECT_VIEW_NOT_FOUND_ERROR, 
					"Could not find view for object: " + objectId, 
					logger, null);
		}

		final ObjectMapper objMapper = new ObjectMapper();

		if (bypass == null) {
			bypass = false;
		}

		try {
			// This should be an JSON array.
			final JsonNode rootNode = objMapper.readValue(is, JsonNode.class);
			styleMapper.updateView(view, rootNode, getLexicon(NO_VISUAL_LEXICON_ERROR), bypass);
		} catch (Exception e) {
			//throw getError("Could not parse the input JSON for updating view because: " + e.getMessage(), e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					RESOURCE_URN, 
					INVALID_PARAMETER_ERROR, 
					"Could not parse the input JSON for updating view because: " + e.getMessage(), 
					logger, e);
		}
		// Repaint
		networkView.updateView();
		return Response.ok().build();
	}

	@PUT
	@Path("/{viewId}/network")
	@Consumes(MediaType.APPLICATION_JSON)
	@Operation(summary="Update the Visual Properties for a Network View",
	description="Updates the Visual Properties in the Network View specified by the `viewId` and `networkId` parameters.\n\nExample Visual Properties:\n" + ModelConstants.NETWORK_VISUAL_PROPERTY_EXAMPLES + "\n\n"
			+ ModelConstants.VISUAL_PROPERTIES_REFERENCES +"\n\n"
			+ BYPASS_NOTES)
	@RequestBody(description="A list of Visual Properties and their values.", required=true, content = 
							 @Content(schema=@Schema(type = "array", implementation=VisualPropertyValueModel.class)))
	public Response updateNetworkView(
			@Parameter(description="Network SUID") @PathParam("networkId") Long networkId, 
			@Parameter(description="Network View SUID") @PathParam("viewId") Long viewId,
			@Parameter(description="Bypass the Visual Style with these properties", schema=@Schema(defaultValue="false")) @QueryParam("bypass") Boolean bypass, 
			@Parameter(hidden=true) final InputStream is) {
		final CyNetworkView networkView = getView(networkId, viewId);
		final ObjectMapper objMapper = new ObjectMapper();

		if (bypass == null) {
			bypass = false;
		}

		try {
			// This should be an JSON array.
			final JsonNode rootNode = objMapper.readValue(is, JsonNode.class);
			styleMapper.updateView(networkView, rootNode, getLexicon(NO_VISUAL_LEXICON_ERROR), bypass);
		} catch (Exception e) {
			//throw getError("Could not parse the input JSON for updating view because: " + e.getMessage(), e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					RESOURCE_URN, 
					INVALID_PARAMETER_ERROR, 
					"Could not parse the input JSON for updating view because: " + e.getMessage(), 
					logger, e);
		}
		// Repaint
		networkView.updateView();

		return Response.ok().build();
	}


	@GET
	@Path("/{viewId}/network")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary = "Get the Visual Properties for a Network View", 
	description="Returns a list of the Visual Properties for the Network View specified by the `viewId` and `networkId` parameters.\n\n"
			+ ModelConstants.VISUAL_PROPERTIES_REFERENCES)
	@ApiResponses(value = { 
			@ApiResponse(responseCode = "200", description = "An array of visual properties", 
		             content = { 
										@Content( array = @ArraySchema(
										    schema = @Schema(implementation = VisualPropertyValueModel.class)))
								 })
	})
	public Response getNetworkVisualProps(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId, 
			@Parameter(description="SUID of the Network View") @PathParam("viewId") Long viewId) {
		return this.getViews(networkId, viewId, "network", null);
	}

	@GET
	@Path("/{viewId}/{objectType}/{objectId}")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get the Visual Properties for a Node or Edge Object",
	description="Gets a list of Visual Properties for the Object specified by the `objectId` "
			+ "and `objectType` parameters in the Network View specified by the "
			+ "`viewId` and `networkId` parameters.\n\n"
			+ ModelConstants.VISUAL_PROPERTIES_REFERENCES +"\n\n")
	@ApiResponses(value = { 
			@ApiResponse(responseCode = "200", description = "An array of visual properties", 
		             content = { 
										@Content( array = @ArraySchema(
										    schema = @Schema(implementation = VisualPropertyValueModel.class)))
								 })
	})
	public String getView(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId, 
			@Parameter(description="SUID of the Network View") @PathParam("viewId") Long viewId,
			@Parameter(description="Type of Object", content=@Content(
				schema=@Schema(allowableValues={"nodes","edges"}))) @PathParam("objectType") String objectType,
			@Parameter(description="SUID of the Object")@PathParam("objectId") Long objectId) {
		final CyNetworkView networkView = getView(networkId, viewId);

		View<? extends CyIdentifiable> view = getObjectView(networkView, objectType, objectId);
		Collection<VisualProperty<?>> lex = getVisualProperties(objectType);

		if(view == null) {
			//throw getError("Could not find view.", new IllegalArgumentException(), Response.Status.NOT_FOUND);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					RESOURCE_URN, 
					OBJECT_VIEW_NOT_FOUND_ERROR, 
					"Could not find view for object: " + objectId, 
					logger, null);
		}

		try {
			return styleSerializer.serializeView(view, lex);
		} catch (IOException e) {
			//throw getError("Could not serialize the view object.", e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					SERIALIZATION_ERROR, 
					"Could not serialize the view object.", 
					getResourceLogger(), e);
		}
	}

	private Collection<VisualProperty<?>> getVisualProperties(String objectType) {
		Collection<VisualProperty<?>> vps = null;

		if(nodeLexicon == null) {
			initLexicon();
		}

		if(objectType.equals("nodes")) {
			vps = nodeLexicon;
		} else if(objectType.equals("edges")) {
			vps = edgeLexicon;
		} else if(objectType.equals("network")) {
			vps = networkLexicon;
		}
		return vps;
	}

	private View<? extends CyIdentifiable> getObjectView(CyNetworkView networkView, String objectType, Long objectId) {
		View<? extends CyIdentifiable> view = null;

		if(objectType.equals("nodes")) {
			CyNode cyNode = networkView.getModel().getNode(objectId);
			if (cyNode != null) {
				view = networkView.getNodeView(cyNode);
			}
		} else if(objectType.equals("edges")) {
			CyEdge cyEdge = networkView.getModel().getEdge(objectId);
			if (cyEdge != null) {
				view = networkView.getEdgeView(networkView.getModel().getEdge(objectId));
			}
		} else if (objectType.equals("network")) {
			view = networkView;
		} else {
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					RESOURCE_URN, 
					OBJECT_TYPE_NOT_FOUND_ERROR, 
					"Object type not found: " + objectType, 
					logger, null);

		}
		return view;
	}

	@GET
	@Path("/{viewId}/{objectType}/{objectId}/{visualProperty}")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get a Visual Property for an Object",
	description="Gets the Visual Property specificed by the `visualProperty` parameter for the"
			+ " node or edge specified by the `objectId` parameter in the Network View "
			+ "specified by the `viewId` and `networkId` parameters.\n\n"
			+ ModelConstants.VISUAL_PROPERTIES_REFERENCES +"\n\n")
	@ApiResponses(value = { 
			@ApiResponse(responseCode = "200", description = "A visual property for an object", 
		             content = { 
										@Content( schema = @Schema(implementation = VisualPropertyValueModel.class))
								 })
	})
	public String getSingleVisualPropertyValue(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId, 
			@Parameter(description="SUID of the Network View") @PathParam("viewId") Long viewId,
			@Parameter(description="Type of Object", content=@Content(
				schema=@Schema(allowableValues={"nodes","edges"}))) @PathParam("objectType") String objectType,
			@Parameter(description="SUID of the Object")@PathParam("objectId") Long objectId, 
			@Parameter(description="Name of the Visual Property", example="NODE_SHAPE")@PathParam("visualProperty") String visualProperty) {
		final CyNetworkView networkView = getView(networkId, viewId);

		if (objectType == null || (!objectType.equals("nodes") && !objectType.equals("edges"))) {
			//throw getError("Object type " + objectType + " not recognized", new IllegalArgumentException(), Response.Status.NOT_FOUND);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					RESOURCE_URN, 
					OBJECT_TYPE_NOT_FOUND_ERROR, 
					"Object type not found:" + objectType, 
					logger, null);
		}

		Collection<VisualProperty<?>> vps = getVisualProperties(objectType);
		View<? extends CyIdentifiable> view = getObjectView(networkView, objectType, objectId);

		if(view == null) {
			//throw getError("Could not find view.", new IllegalArgumentException(), Response.Status.NOT_FOUND);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					RESOURCE_URN, 
					OBJECT_VIEW_NOT_FOUND_ERROR, 
					"Could not find view.", 
					logger, null);
		}

		return getSingleVp(visualProperty, view, vps);
	}

	private static class SingleVisualPropertyResponse extends CIResponse<VisualPropertyValueModel> {};

	@GET
	@Path("/{viewId}/{objectType}/{objectId}/{visualProperty}/bypass")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get the Visual Properties a Visual Style is bypassed with",
	description = "Gets the bypass Visual Property specified by the `visualProperty` parameter from "
			+ "the object specified by the `objectId` and `objectType` parameters in the Network "
			+ "View Specified by the `viewId` and `networkId` parameters. The response is the "
			+ "Visual Property that is used in place of the definition provided by the Visual "
			+ "Style.\n\n"
			+ ModelConstants.VISUAL_PROPERTIES_REFERENCES +"\n\n"
			)
	@ApiResponses(value = {
		@ApiResponse(responseCode = "200", description = "Success", content = { @Content(schema = @Schema(implementation = SingleVisualPropertyResponse.class)) }),
	})
	public Response getSingleVisualPropertyValueBypass(
			@Parameter(description="Network SUID") @PathParam("networkId") Long networkId, 
			@Parameter(description="Network View SUID") @PathParam("viewId") Long viewId,
			@Parameter(description="Type of Object", content=@Content(
				schema=@Schema(allowableValues={"nodes","edges"}))) @PathParam("objectType") String objectType,
			@Parameter(description="SUID of the Object") @PathParam("objectId") Long objectId, 
			@Parameter(description="Name of the Visual Property")@PathParam("visualProperty") String visualProperty) {

		CyNetworkView networkView = getNetworkViewCI(networkId, viewId);

		View<? extends CyIdentifiable> view = getObjectView(networkView, objectType, objectId);

		if (view == null) {
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					RESOURCE_URN, 
					OBJECT_VIEW_NOT_FOUND_ERROR, 
					"Could not find object view: " + objectId, 
					logger, null);
		}



		VisualProperty<Object> targetVp = (VisualProperty<Object>) getTargetVisualPropertyCI(view, objectType, visualProperty, true);

		VisualPropertyValueModel entity = new VisualPropertyValueModel();
		entity.visualProperty = targetVp.getIdString();
		Object value = view.getVisualProperty(targetVp);
		if  (targetVp.getRange().getType().equals(Boolean.class)
				|| targetVp.getRange().getType().equals(String.class)
				||	Number.class.isAssignableFrom(targetVp.getRange().getType())) {
			entity.value = value;
		} else {
			entity.value = targetVp.toSerializableString(value);
		}
		return Response.ok(ciResponseFactory.getCIResponse(entity)).build();

	}

	private CyNetworkView getNetworkViewCI(Long networkId, Long viewId) throws WebApplicationException {
		CyNetworkView networkView = null;
		try {
			networkView = getView(networkId, viewId);
		} catch(NotFoundException e) {
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					RESOURCE_URN, 
					NETWORK_VIEW_NOT_FOUND_ERROR, 
					e.getMessage(), 
					logger, e);
		}
		return networkView;
	}

	private VisualProperty<?> getTargetVisualPropertyCI(View<? extends CyIdentifiable> view, String objectType, String visualProperty, boolean mustExist) throws WebApplicationException {
		Collection<VisualProperty<?>> vps = getVisualProperties(objectType);

		VisualProperty<?> targetVp = null;
		for(final VisualProperty<?> vp: vps) {
			if(vp.getIdString().equals(visualProperty)) {
				if (mustExist) {
					if (view.isDirectlyLocked(vp)) {
						targetVp = vp;
					}
				} else {
					targetVp = vp;
				}
				break;
			}
		}
		if(targetVp == null) {
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					getResourceURI(), 
					VISUAL_PROPERTY_DOES_NOT_EXIST_ERROR, 
					"Bypass Visual Property does not exist: " + visualProperty, 
					getResourceLogger(), null);
		}
		return targetVp;
	}

	@PUT
	@Path("/{viewId}/{objectType}/{objectId}/{visualProperty}/bypass")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Bypass a Visual Style with a set Visual Property",
	description="Bypasses the Visual Style of the object specified by the `objectId` and "
			+ "`objectType` parameters, in the Network View specified by the `viewId` and "
			+ "`networkId` parameters. The Visual Property included in the message body "
			+ "will be used instead of the definition provided by the Visual Style.\n\n"
			+ "Examples of Visual Properties:\n\n" 
			+ ModelConstants.NODE_VISUAL_PROPERTY_EXAMPLE + "\n" 
			+ ModelConstants.EDGE_VISUAL_PROPERTY_EXAMPLE + "\n" 
			+ ModelConstants.NETWORK_VISUAL_PROPERTY_EXAMPLE + "\n\n"
			+ ModelConstants.VISUAL_PROPERTIES_REFERENCES)
	@RequestBody(description="A Visual Properties and its value.", required=true, content = 
							 @Content(schema=@Schema(implementation=VisualPropertyValueModel.class)))
	public Response putSingleVisualPropertyValueBypass(
			@Parameter(description="Network SUID") @PathParam("networkId") Long networkId, 
			@Parameter(description="Network View SUID") @PathParam("viewId") Long viewId,
			@Parameter(description="Type of Object", content=@Content(
				schema=@Schema(allowableValues={"nodes","edges"}))) @PathParam("objectType") String objectType,
			@Parameter(description="SUID of the Object")@PathParam("objectId") Long objectId, 
			@Parameter(description="Name of the Visual Property")@PathParam("visualProperty") String visualProperty,
			@Parameter(hidden= true)final InputStream inputStream) {

		CyNetworkView networkView = getNetworkViewCI(networkId, viewId);

		View<? extends CyIdentifiable> view = getObjectView(networkView, objectType, objectId);

		if (view == null) {
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					RESOURCE_URN, 
					OBJECT_VIEW_NOT_FOUND_ERROR, 
					"Could not find object view: " + objectId, 
					logger, null);
		}

		getTargetVisualPropertyCI(view, objectType, visualProperty, false);

		try {
			final ObjectMapper objMapper = new ObjectMapper();
			final JsonNode rootNode = objMapper.readValue(inputStream, JsonNode.class);
			styleMapper.updateViewVisualProperty(view, rootNode, getLexicon(NO_VISUAL_LEXICON_ERROR), true);
		} catch (Exception e) {
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					RESOURCE_URN, 
					INVALID_PARAMETER_ERROR, 
					"Could not parse the input JSON for updating view. Reason: " + e.getMessage(), 
					logger, e);
		}
		return Response.ok().entity(ciResponseFactory.getCIResponse(new Object())).build();
	}

	@DELETE
	@Path("/{viewId}/{objectType}/{objectId}/{visualProperty}/bypass")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Delete the Visual Property a Visual Style is bypassed with",
	description="Deletes the bypass Visual Property specified by the `visualProperty` parameter from "
			+ "the object specified by the `objectId` and `objectType` parameters in the Network "
			+ "View Specified by the `viewId` and `networkId` parameters. When this is done, the "
			+ "Visual Property will be defined by the Visual Style\n\n"
			+ ModelConstants.VISUAL_PROPERTIES_REFERENCES +"\n\n")
	@ApiResponses(value = { 
			@ApiResponse(responseCode = "200", description = "A simple response", 
		             content = { 
										@Content( schema = @Schema(implementation = CIResponse.class))
								 })
	})
	public Response deleteSingleVisualPropertyValueBypass(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId, 
			@Parameter(description="SUID of the Network View") @PathParam("viewId") Long viewId,
			@Parameter(description="Type of Object", content=@Content(
				schema=@Schema(allowableValues={"nodes","edges"}))) @PathParam("objectType") String objectType,
			@Parameter(description="SUID of Object")@PathParam("objectId") Long objectId, 
			@Parameter(description="Name of the Visual Property")@PathParam("visualProperty") String visualProperty) {

		CyNetworkView networkView = getNetworkViewCI(networkId, viewId);

		View<? extends CyIdentifiable> view = getObjectView(networkView, objectType, objectId);

		if (view == null) {
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					RESOURCE_URN, 
					OBJECT_VIEW_NOT_FOUND_ERROR, 
					"Could not find object view: " + objectId, 
					logger, null);
		}

		VisualProperty<?> targetVp = getTargetVisualPropertyCI(view, objectType, visualProperty, true);

		view.clearValueLock(targetVp);

		return Response.ok().entity(ciResponseFactory.getCIResponse(new Object())).build();
	}


	@GET
	@Path("/{viewId}/network/{visualProperty}")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get a network Visual Property",
	description="Gets the Network Visual Property specificed by the `visualProperty`, `viewId`, and `networkId` parameters.\n\n"
			+ ModelConstants.VISUAL_PROPERTIES_REFERENCES)
	public String getNetworkVisualProp(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId, 
			@Parameter(description="SUID of the Network View") @PathParam("viewId") Long viewId,
			@Parameter(description="Name of the Visual Property") @PathParam("visualProperty") String visualProperty) {
		final CyNetworkView networkView = getView(networkId, viewId);

		if(nodeLexicon == null) {
			initLexicon();
		}
		return getSingleVp(visualProperty, networkView, networkLexicon);
	}

	@PUT
	@Path("/{viewId}/network/{visualProperty}/bypass")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Bypass the Network Visual Style with a set Visual Property",
	description="Bypasses the Visual Style of the Network with the Visual Property specificed by the `visualProperty`, `viewId`, and `networkId` parameters.\n\n"
			+ ModelConstants.VISUAL_PROPERTIES_REFERENCES)
	@ApiResponses(value = { 
			@ApiResponse(responseCode = "200", description = "A simple response", 
		             content = { 
										@Content( schema = @Schema(implementation = CIResponse.class))
								 })
	})
	@RequestBody(description="A Visual Properties and its value.", required=true, content = 
							 @Content(schema=@Schema(implementation=VisualPropertyValueModel.class)))
	public Response putNetworkVisualPropBypass(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId, 
			@Parameter(description="SUID of the Network View") @PathParam("viewId") Long viewId,
			@Parameter(description="Name of the Visual Property") @PathParam("visualProperty") String visualProperty,
			@Parameter(hidden=true) final InputStream is) {
		final CyNetworkView networkView = getNetworkViewCI(networkId, viewId);

		if(nodeLexicon == null) {
			initLexicon();
		}

		getTargetVisualPropertyCI(networkView, "network", visualProperty, false);

		try {
			final ObjectMapper objMapper = new ObjectMapper();
			final JsonNode rootNode = objMapper.readValue(is, JsonNode.class);
			styleMapper.updateViewVisualProperty(networkView, rootNode, getLexicon(NO_VISUAL_LEXICON_ERROR), true);
		} catch (Exception e) {
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					RESOURCE_URN, 
					INVALID_PARAMETER_ERROR, 
					"Could not parse the input JSON for updating view. Reason: " + e.getMessage(), 
					logger, e);
		}
		return Response.ok().entity(ciResponseFactory.getCIResponse(new Object())).build();
	}

	@DELETE
	@Path("/{viewId}/network/{visualProperty}/bypass")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Deletes the Visual Property the Network Visual Style is bypassed with",
	description="Deletes the bypass Visual Property specificed by the `visualProperty`, `viewId`, and `networkId` parameters. When this is done, the " + 
			"Visual Property will be defined by the Visual Style\n\n" + 
			ModelConstants.VISUAL_PROPERTIES_REFERENCES)
	@ApiResponses(value = { 
			@ApiResponse(responseCode = "200", description = "A simple response", 
		             content = { 
										@Content( schema = @Schema(implementation = CIResponse.class))
								 })
	})
	public Response deleteNetworkVisualProp(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId, 
			@Parameter(description="SUID of the Network View") @PathParam("viewId") Long viewId,
			@Parameter(description="Name of the Visual Property") @PathParam("visualProperty") String visualProperty) {
		CyNetworkView networkView = getNetworkViewCI(networkId, viewId);

		VisualProperty<?> targetVp = getTargetVisualPropertyCI(networkView, "network", visualProperty, true);

		networkView.clearValueLock(targetVp);

		return Response.ok().entity(ciResponseFactory.getCIResponse(new Object())).build();
	}

	@GET
	@Path("/{viewId}/network/{visualProperty}/bypass")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get the Visual Property the Network Visual Style is bypassed with",
	description="Gets the bypass Visual Property specified by the `visualProperty`, `viewId`, and `networkId` parameters. " + 
			" The response is the Visual Property that is used in place of the definition provided by the Visual "
			+ "Style.\n\n"
			+ ModelConstants.VISUAL_PROPERTIES_REFERENCES)
	@ApiResponses(value = { 
			@ApiResponse(responseCode = "200", description = "A visual property", 
		             content = { 
										@Content( schema = @Schema(implementation = SingleVisualPropertyResponse.class))
								 })
	})
	public Response getNetworkVisualPropBypass(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId, 
			@Parameter(description="SUID of the Network View") @PathParam("viewId") Long viewId,
			@Parameter(description="Name of the Visual Property") @PathParam("visualProperty") String visualProperty) {
		CyNetworkView networkView = getNetworkViewCI(networkId, viewId);

		VisualProperty<Object> targetVp = (VisualProperty<Object>) getTargetVisualPropertyCI(networkView, "network", visualProperty, true);

		VisualPropertyValueModel entity = new VisualPropertyValueModel();
		entity.visualProperty = targetVp.getIdString();
		Object value = networkView.getVisualProperty(targetVp);
		if  (targetVp.getRange().getType().equals(Boolean.class)
				|| targetVp.getRange().getType().equals(String.class)
				||	Number.class.isAssignableFrom(targetVp.getRange().getType())) {
			entity.value = value;
		} else {
			entity.value = targetVp.toSerializableString(value);
		}
		return Response.ok(ciResponseFactory.getCIResponse(entity)).build();
	}

	private String getSingleVp(final String visualProperty, final View<? extends CyIdentifiable> view, 
			final Collection<VisualProperty<?>> vps) {
		VisualProperty<?> targetVp = null;
		for(final VisualProperty<?> vp: vps) {
			if(vp.getIdString().equals(visualProperty)) {
				targetVp = vp;
				break;
			}
		}
		if(targetVp == null) {
			//throw getError("Could not find such Visual Property: " + visualProperty , new NotFoundException(), Response.Status.NOT_FOUND);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					getResourceURI(), 
					VISUAL_PROPERTY_DOES_NOT_EXIST_ERROR, 
					"Visual Property does not exist: " + visualProperty, 
					getResourceLogger(), null);
		}

		try {
			return styleSerializer.serializeSingleVisualProp(view, targetVp);
		} catch (IOException e) {
			//throw getError("Could not serialize the view object.", e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					SERIALIZATION_ERROR, 
					"Could not serialize the view object.", 
					getResourceLogger(), e);
		}
	}


	@GET
	@Path("/{viewId}/currentStyle")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get the current Visual Style for a Network View",
	description="Returns the current Visual Style used by the Network View specified by "
			+ "the `networkId` and `viewId` parameters.",
			tags = {CyRESTSwagger.CyRESTSwaggerConfig.VISUAL_STYLES_TAG})
	@ApiResponses(value = { 
			@ApiResponse(responseCode = "200", description = "The current visual style", 
		             content = { 
										@Content( schema = @Schema(implementation = VisualStyleModel.class))
								 })
	})
	public String getCurrentStyle(
			@Parameter(description="SUID of the Network")@PathParam("networkId") Long networkId, 
			@Parameter(description="SUID of the Network View") @PathParam("viewId") Long viewId
			) {

		CyNetworkView networkView = getNetworkViewCI(networkId, viewId);
		
		VisualStyle style = vmm.getVisualStyle(networkView);
		
		try {
			return styleSerializer.serializeStyle(getLexicon(NO_VISUAL_LEXICON_ERROR).getAllVisualProperties(), style);
		} catch (IOException e) {
			//throw getError("Could not get Visual Style JSON.", e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					RESOURCE_URN, 
					INTERNAL_METHOD_ERROR, 
					"Could not get Visual Style JSON.", 
					logger, e);
		}
	}
	
	@GET
	@Path("/{viewId}/{objectType}")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get all set values for a specific Visual Property",
	description="Returns a list of all Visual Property values for the Visual Property specified by "
			+ "the `visualProperty` and `objectType` parameters, in the Network View specified by the "
			+ "`viewId` and `networkId` parameters.\n\n"
			+ ModelConstants.VISUAL_PROPERTIES_REFERENCES)
	@ApiResponses(value = { 
			@ApiResponse(responseCode = "200", description = "An array of visual property values", 
		             content = { 
										@Content( array = @ArraySchema(
										    schema = @Schema(implementation = ObjectVisualPropertyValueModel.class)))
								 })
	})
	public Response getViews(
			@Parameter(description="SUID of the Network")@PathParam("networkId") Long networkId, 
			@Parameter(description="SUID of the Network View") @PathParam("viewId") Long viewId,
			@Parameter(description="Type of Object", content=@Content(
				schema=@Schema(allowableValues={"nodes","edges","network"}))) @PathParam("objectType") String objectType,
			@Parameter(description="Name of the Visual Property", example="NODE_SHAPE") @QueryParam("visualProperty") String visualProperty) {

		if(visualProperty != null) {
			final String result = getSingleVisualPropertyOfViews(networkId, viewId, objectType, visualProperty);
			return Response.ok(result).build();
		}

		Collection<VisualProperty<?>> vps = getVisualProperties(objectType);

		return Response.ok(getViewForVPList(networkId, viewId, objectType, vps)).build();
	}

	private final String getViewForVPList(final Long networkId, final Long viewId, final String objectType, Collection<VisualProperty<?>> vps) {
		final CyNetworkView networkView = getView(networkId, viewId);
		Collection<? extends View<? extends CyIdentifiable>> graphObjects = null;

		if(objectType.equals("nodes")) {
			graphObjects = networkView.getNodeViews();
		} else if(objectType.equals("edges")) {
			graphObjects = networkView.getEdgeViews();
		} else if(objectType.equals("network")) {
			try {
				return styleSerializer.serializeView(networkView, vps);
			} catch (IOException e) {
				//throw getError("Could not serialize the view object.", e, Response.Status.INTERNAL_SERVER_ERROR);
				throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
						getResourceURI(), 
						SERIALIZATION_ERROR, 
						"Could not serialize the view object.", 
						getResourceLogger(), e);
			}
		} 

		if(graphObjects == null || graphObjects.isEmpty()) {
			//throw getError("Could not find views.", new IllegalArgumentException(), Response.Status.NOT_FOUND);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(),  
					RESOURCE_URN,  
					OBJECT_VIEW_NOT_FOUND_ERROR,  
					"Could not find views.",  
					logger, null); 
		}
		try {
			return styleSerializer.serializeViews(graphObjects, vps);
		} catch (IOException e) {
			//throw getError("Could not serialize the view object.", e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					SERIALIZATION_ERROR, 
					"Could not serialize the view object.", 
					getResourceLogger(), e);
		}
	}	


	private final String getSingleVisualPropertyOfViews(Long networkId, Long viewId,
			String objectType, String visualPropertyName) {
		if(nodeLexicon == null) {
			initLexicon();
		}

		final Collection<VisualProperty<?>> vps = new HashSet<>();
		//VisualProperty<?> vp = null;

		if(objectType.equals("nodes")) {
			vps.add(lexicon.lookup(CyNode.class, visualPropertyName));
		} else if(objectType.equals("edges")) {
			vps.add(lexicon.lookup(CyEdge.class, visualPropertyName));
		}

		if(vps.size() == 0) {
			//throw getError("Visual Property does not exist: " + visualPropertyName, new NotFoundException(), Response.Status.NOT_FOUND);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					getResourceURI(), 
					VISUAL_PROPERTY_DOES_NOT_EXIST_ERROR, 
					"Visual Property does not exist: " + visualPropertyName, 
					getResourceLogger(), null);
		}

		//vps.add(vp);
		return getViewForVPList(networkId, viewId, objectType, vps);

	}

	private final CyNetworkView getView(Long networkId, Long viewId) {
		final Collection<CyNetworkView> views = this.getCyNetworkViews(NETWORK_NOT_FOUND_ERROR, NO_VIEWS_FOR_NETWORK_ERROR, networkId);
		for (final CyNetworkView view : views) {
			final Long vid = view.getSUID();
			if (vid.equals(viewId)) {
				return view;
			}
		}
		//throw new NotFoundException("Could not find view: " + viewId);
		throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
				RESOURCE_URN, 
				NETWORK_VIEW_NOT_FOUND_ERROR, 
				"Could not find network view: " + viewId, 
				logger, null);
	}
}
