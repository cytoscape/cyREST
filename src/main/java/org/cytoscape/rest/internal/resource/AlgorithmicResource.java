package org.cytoscape.rest.internal.resource;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.osgi.service.component.annotations.Reference;

import org.cytoscape.model.CyNetwork;
import org.cytoscape.rest.internal.ClearAllEdgeBends;
import org.cytoscape.rest.internal.EdgeBundler;
import org.cytoscape.rest.internal.datamapper.MapperUtil;
import org.cytoscape.rest.internal.model.LayoutColumnTypesModel;
import org.cytoscape.rest.internal.model.LayoutModel;
import org.cytoscape.rest.internal.model.LayoutParameterModel;
import org.cytoscape.rest.internal.model.LayoutParameterValueModel;
import org.cytoscape.rest.internal.model.MessageModel;
import org.cytoscape.rest.internal.task.HeadlessTaskMonitor;
import org.cytoscape.rest.internal.task.ResourceManager;
import org.cytoscape.task.NetworkCollectionTaskFactory;
import org.cytoscape.task.NetworkTaskFactory;
import org.cytoscape.task.NetworkViewTaskFactory;
import org.cytoscape.task.NetworkViewCollectionTaskFactory;

import org.cytoscape.view.layout.CyLayoutAlgorithm;
import org.cytoscape.view.layout.CyLayoutAlgorithmManager;
import org.cytoscape.view.model.CyNetworkView;
import org.cytoscape.view.model.CyNetworkViewManager;
import org.cytoscape.view.vizmap.VisualMappingManager;
import org.cytoscape.view.vizmap.VisualStyle;
import org.cytoscape.work.TaskIterator;
import org.cytoscape.work.TaskMonitor;
import org.cytoscape.work.Tunable;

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
 * 
 * Algorithmic resources.
 * Runs Cytoscape tasks, such as layouts or apply Style.
 * 
 */
@Tag(name="Algorithms")
@Component(service = AlgorithmicResource.class, property = { "osgi.jaxrs.resource=true" }, immediate=true)
@Path("/v1/apply")
public class AlgorithmicResource extends AbstractResource {

	private TaskMonitor headlessTaskMonitor;

	@Reference
	private CyLayoutAlgorithmManager layoutManager;

	@Reference(target = "(title=Fit Content)")
	private NetworkViewTaskFactory fitContent;

	@Reference
	private CyNetworkViewManager networkViewManager;

	private EdgeBundler edgeBundler;
	
	private ClearAllEdgeBends clearAllEdgeBends;

	private static final String RESOURCE_URN = "apply";

	public AlgorithmicResource() {
		super();
		headlessTaskMonitor = new HeadlessTaskMonitor();
	}

	@Reference
	protected void init(ResourceManager manager) {
		super.init(manager);

		final NetworkTaskFactory edgeBundlerTF = manager.getService(NetworkTaskFactory.class, "(title=All Nodes and Edges)");
		final NetworkViewCollectionTaskFactory clearEdgeBends = manager.getService(NetworkViewCollectionTaskFactory.class, "(id=clearAllEdgeBendsFactory)");

		edgeBundler = new EdgeBundlerImpl(edgeBundlerTF);
		clearAllEdgeBends = new ClearAllEdgeBendsImpl(clearEdgeBends);
	}

	/*
	public void init(final ResourceManager manager) {
		super.init(manager);
		headlessTaskMonitor = new HeadlessTaskMonitor();
		layoutManager = manager.getService(CyLayoutAlgorithmManager.class);
		fitContent = manager.getService(NetworkViewTaskFactory.class, "(title=Fit Content)");
		networkViewManager = manager.getService(CyNetworkViewManager.class);

		final NetworkTaskFactory edgeBundlerTF = manager.getService(NetworkTaskFactory.class, "(title=All Nodes and Edges)");
		final NetworkViewCollectionTaskFactory clearEdgeBends = manager.getService(NetworkViewCollectionTaskFactory.class, "(id=clearAllEdgeBendsFactory)");

		edgeBundler = new EdgeBundlerImpl(edgeBundlerTF);
	}
	*/

	@Override
	public String getResourceURI() {
		return RESOURCE_URN;
	}
	
	private final static Logger logger = LoggerFactory.getLogger(AlgorithmicResource.class);
	
	@Override
	public Logger getResourceLogger() {
		return logger;
	}
	
	private static final int NETWORK_NOT_FOUND_ERROR= 1;
	private static final int NETWORK_VIEW_NOT_FOUND_ERROR = 2;
	private static final int LAYOUT_ALGORITHM_NOT_FOUND_ERROR = 3;
	private static final int STYLE_NOT_FOUND_ERROR = 4;
	
	private static final int ALGORITHM_EXECUTION_ERROR = 5;
	private static final int INVALID_PARAMETER_ERROR = 6;
	private static final int ILLEGAL_Y_FILES_ACCESS_ERROR  = 7;
	
	@GET
	@Path("/layouts/{algorithmName}/{networkId}")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Apply a Layout to a Network", 
		description="Applies the Layout specified by the `algorithmName` parameter to the Network "
				+ "specified by the `networkId` parameter. If the Layout is has an option to "
				+ "use a Column, it can be specified by the `column` parameter.",
		tags={CyRESTSwagger.CyRESTSwaggerConfig.LAYOUTS_TAG})
	public MessageModel applyLayout(
			@Parameter(description="Name of layout algorithm", example="circular") @PathParam("algorithmName") String algorithmName,
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId,
			@Parameter(description="Name of the Column to be used by the Layout", required=false) @QueryParam("column") String column) {
		
		throw404ifYFiles(algorithmName);
		
		final CyNetwork network = getCyNetwork(NETWORK_NOT_FOUND_ERROR, networkId);
		final Collection<CyNetworkView> views = 
				this.networkViewManager.getNetworkViews(network);
		if (views.isEmpty()) {
			//throw new NotFoundException(
			//		"Could not find view for the network with SUID: " 
			//		+ networkId);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					getResourceURI(), 
					NETWORK_VIEW_NOT_FOUND_ERROR, 
					"Could not find view for the network with SUID: " + networkId, 
					getResourceLogger(), null);
		}

		final CyNetworkView view = views.iterator().next();
		final CyLayoutAlgorithm layout = this.layoutManager.getLayout(algorithmName);
		if (layout == null) {
			//throw new NotFoundException("No such layout algorithm: " + algorithmName);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					getResourceURI(), 
					LAYOUT_ALGORITHM_NOT_FOUND_ERROR, 
					"No such layout algorithm: " + algorithmName, 
					getResourceLogger(), null);
		}

		String columnForLayout = column;
		if(columnForLayout == null) {
			columnForLayout = "";
		}
		
		final TaskIterator itr = layout.createTaskIterator(view,
				layout.getDefaultLayoutContext(),
				CyLayoutAlgorithm.ALL_NODE_VIEWS, columnForLayout);
		try {
			itr.next().run(headlessTaskMonitor);
		} catch (Exception e) {
			//throw getError("Could not apply layout.", e,
			//		Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					ALGORITHM_EXECUTION_ERROR, 
					"Could not apply layout.", 
					getResourceLogger(), e);
		}
	
		return new MessageModel("Layout finished.");		
	}
	
	@GET
	@Path("/layouts/{algorithmName}")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get all details of a Layout algorithm", tags={CyRESTSwagger.CyRESTSwaggerConfig.LAYOUTS_TAG},
	 description = "Returns all the details, including names, parameters, and compatible column types for the Layout algorithm "
	 		+ "specified by the `algorithmName` parameter."
			)
	@ApiResponses(value = {
		@ApiResponse(responseCode = "200", description = "Success", content = { @Content(schema = @Schema(implementation = LayoutModel.class)) }),
	})
	public Response getLayout(
			@Parameter(description="Name of the Layout algorithm") @PathParam("algorithmName") String algorithmName) {
		
		throw404ifYFiles(algorithmName);
		
		final CyLayoutAlgorithm layout = this.layoutManager.getLayout(algorithmName);
		if (layout == null) {
			//throw new NotFoundException("No such layout algorithm: " + algorithmName);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					getResourceURI(), 
					LAYOUT_ALGORITHM_NOT_FOUND_ERROR, 
					"No such layout algorithm: " + algorithmName, 
					getResourceLogger(), null);
		}

		Map<String, Object> params;
		try {
			params = getLayoutDetails(layout);
		} catch (Exception e) {
			//throw getError("Could not get layout parameters.", e,
			//		Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					INVALID_PARAMETER_ERROR, 
					"Could not get layout parameters.", 
					getResourceLogger(), e);
		}
		return Response.status(Response.Status.OK)
				.entity(params)
				.type(MediaType.APPLICATION_JSON).build();
	}
	
	@GET
	@Path("/layouts/{algorithmName}/parameters")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get Layout parameters", tags={CyRESTSwagger.CyRESTSwaggerConfig.LAYOUTS_TAG},
			description="Returns all editable parameters for the Layout algorithm specified by the "
					+ "`algorithmName` parameter.")
	@ApiResponses(value = {
		@ApiResponse(responseCode = "200", description = "Success", 
		             content = { 
										@Content( array = @ArraySchema(
										    schema = @Schema(implementation = LayoutParameterModel.class)))
								 }),
	})
	public Response getLayoutParameters(
			@Parameter(description="Name of the Layout algorithm") @PathParam("algorithmName") String algorithmName) {
		
		throw404ifYFiles(algorithmName);
		
		final CyLayoutAlgorithm layout = this.layoutManager.getLayout(algorithmName);
		if (layout == null) {
			//throw new NotFoundException("No such layout algorithm: " + algorithmName);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					getResourceURI(), 
					LAYOUT_ALGORITHM_NOT_FOUND_ERROR, 
					"No such layout algorithm: " + algorithmName, 
					getResourceLogger(), null);
		}

		final List<Map<String, Object>> params;
		try {
			params = getLayoutParameterDetails(layout);
		} catch (Exception e) {
			//throw getError("Could not get layout parameters.", e,
			//		Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					INVALID_PARAMETER_ERROR, 
					"Could not get layout parameters.", 
					getResourceLogger(), e);
		}
		
		return Response.status(Response.Status.OK)
				.entity(params)
				.type(MediaType.APPLICATION_JSON).build();
	}
	
	
	@GET
	@Path("/layouts/{algorithmName}/columntypes")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get column data types compatible a Layout algorithm", 
		tags={CyRESTSwagger.CyRESTSwaggerConfig.LAYOUTS_TAG},
		description="Returns a list of all compatible column data types for the Layout algorithm "
				+ "specified by the `algorithmName` parameter.")
	@ApiResponses(value = {
		@ApiResponse(responseCode = "200", description = "Success", content = { @Content(schema = @Schema(implementation = LayoutColumnTypesModel.class)) }),
	})
	public Response getCompatibleColumnDataTypes(
			@Parameter(description="Name of layout algorithm") @PathParam("algorithmName") String algorithmName) {

		throw404ifYFiles(algorithmName);
		
		final CyLayoutAlgorithm layout = this.layoutManager.getLayout(algorithmName);
		if (layout == null) {
			//throw new NotFoundException("No such layout algorithm: " + algorithmName);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					getResourceURI(), 
					LAYOUT_ALGORITHM_NOT_FOUND_ERROR, 
					"No such layout algorithm: " + algorithmName, 
					getResourceLogger(), null);
		}
		final Map<String, Set<String>> result = getCompatibleTypes(layout);
		return Response.status(Response.Status.OK)
				.entity(result)
				.type(MediaType.APPLICATION_JSON).build();
	}
	
	private Map<String, Set<String>> getCompatibleTypes(final CyLayoutAlgorithm layout) {
		final Map<String, Set<String>> result = new HashMap<>();
		Set<Class<?>> compatibleTypes = Collections.emptySet();
		if (layout.getSupportedNodeAttributeTypes().isEmpty() == false) {
			compatibleTypes = layout.getSupportedNodeAttributeTypes();
			final Set<String> nodeSet = compatibleTypes.stream().map(type -> type.getSimpleName())
					.collect(Collectors.toSet());
			result.put("compatibleNodeColumnDataTypes", nodeSet);
		}

		if (layout.getSupportedEdgeAttributeTypes().isEmpty() == false) {
			compatibleTypes = layout.getSupportedEdgeAttributeTypes();
			final Set<String> edgeSet = compatibleTypes.stream().map(type -> type.getSimpleName())
					.collect(Collectors.toSet());
			result.put("compatibleEdgeColumnDataTypes", edgeSet);
		}
		return result;
	}
	
	
	@PUT
	@Path("/layouts/{algorithmName}/parameters")
	@Consumes(MediaType.APPLICATION_JSON)
	@Operation(summary="Update Layout parameters for a Layout algorithm", tags={CyRESTSwagger.CyRESTSwaggerConfig.LAYOUTS_TAG},
	description="Updates the Layout parameters for the Layout algorithm specified by the `algorithmName` parameter."
	)
	@RequestBody(description="A list of Layout Parameters with Values.", required=true, content = 
							 @Content(schema=@Schema(type = "array", implementation=LayoutParameterValueModel.class)))
	public Response updateLayoutParameters(
			@Parameter(description="Name of the layout algorithm") @PathParam("algorithmName") String algorithmName, 
			@Parameter(hidden=true) final InputStream is
			) {
		
		throw404ifYFiles(algorithmName);
		
		final ObjectMapper objMapper = new ObjectMapper();
		final CyLayoutAlgorithm layout = this.layoutManager.getLayout(algorithmName);
		final Object context = layout.getDefaultLayoutContext();
		
		try {
			final Map<String, Class<?>> params = getParameterTypes(layout);
			
		
			
			// This should be an JSON array.
			final JsonNode rootNode = objMapper.readValue(is, JsonNode.class);
			for (final JsonNode entry : rootNode) {
				final String parameterName = entry.get("name").asText();
				final Class<?> type = params.get(parameterName);
				
				if(type == null) {
					//throw new NotFoundException("No such parameter: " + parameterName);
					//Was a 404 above, but params are not in the path, so this was changed below to 500
					throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
							getResourceURI(), 
							INVALID_PARAMETER_ERROR, 
							"No such parameter: " + parameterName, 
							getResourceLogger(), null);
				}
				
				final JsonNode val = entry.get("value");
				final Object value = MapperUtil.getValue(val, params.get(parameterName));
				context.getClass().getField(parameterName).set(context, value);
			}
			
		} catch (Exception e) {
			//throw getError(
			//		"Could not parse the input JSON for updating view because: "
			//				+ e.getMessage(), e,
			//		Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					INVALID_PARAMETER_ERROR, 
					"Could not parse input JSON.", 
					getResourceLogger(), e);
		}
		
		return Response.status(Response.Status.OK)
				.type(MediaType.APPLICATION_JSON).build();
	}
	
	
	private final Map<String, Class<?>> getParameterTypes(final CyLayoutAlgorithm layout) {
		final Object context = layout.getDefaultLayoutContext();
		final List<Field> fields = Arrays.asList(context.getClass().getFields());
		return fields.stream()
			.filter(field -> field.getAnnotation(Tunable.class) != null)
			.collect(Collectors.toMap(Field::getName, Field::getType));
	}
	
	private final Map<String, Object> getLayoutDetails(final CyLayoutAlgorithm layout) throws NoSuchFieldException, SecurityException {
		final Map<String, Object> layoutInfo = new HashMap<String, Object>();
		layoutInfo.put("name", layout.getName());
		layoutInfo.put("longName", layout.toString());
		layoutInfo.put("parameters", getLayoutParameterDetails(layout));
		layoutInfo.put("compatibleColumnDataTypes", getCompatibleTypes(layout));
		return layoutInfo;
	}
	
	private final List<Map<String, Object>> getLayoutParameterDetails(final CyLayoutAlgorithm layout) {
		return Arrays.asList(
				layout.getDefaultLayoutContext().getClass().getFields()
			).stream()
				.filter(field -> field.getAnnotation(Tunable.class) != null)
				.map(field -> buildLayoutParamEntry(layout, field))
				.collect(Collectors.toList());
		
	}
	
	private final Map<String, Object> buildLayoutParamEntry(final CyLayoutAlgorithm layout, final Field field) {
		final Map<String, Object> entryMap = new HashMap<>();
		final Tunable tunable = field.getAnnotation(Tunable.class);
		
		entryMap.put("name", field.getName());
		entryMap.put("description", tunable.description());
		entryMap.put("type", field.getType().getSimpleName());
		try {
			entryMap.put("value", field.get(layout.getDefaultLayoutContext()));
		} catch (IllegalArgumentException e) {
			e.printStackTrace();
		} catch (IllegalAccessException e) {
			e.printStackTrace();
		}
		
		return entryMap;
	}

	@GET
	@Path("/styles/{styleName}/{networkId}")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Apply Visual Style to a network", 
		description="Applies the Visual Style specified by the `styleName` parameter to the network specified by the `networkId` parameter.",
		tags={CyRESTSwagger.CyRESTSwaggerConfig.VISUAL_STYLES_TAG})
	public MessageModel applyStyle(
			@Parameter(description="Name of the Visual Style") @PathParam("styleName") String styleName,
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId
			) {

		final CyNetwork network = getCyNetwork(NETWORK_NOT_FOUND_ERROR, networkId);
		final Set<VisualStyle> styles = vmm.getAllVisualStyles();
		VisualStyle targetStyle = null;
		for (final VisualStyle style : styles) {
			final String name = style.getTitle();
			if (name.equals(styleName)) {
				targetStyle = style;
				break;
			}
		}

		if (targetStyle == null) {
			//throw new NotFoundException("Visual Style does not exist: "
			//		+ styleName);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					getResourceURI(), 
					STYLE_NOT_FOUND_ERROR, 
					"Visual Style does not exist: "	+ styleName, 
					getResourceLogger(), null);
		}

		Collection<CyNetworkView> views = this.networkViewManager
				.getNetworkViews(network);
		if (views.isEmpty()) {
			//throw new NotFoundException(
			//		"Network view does not exist for the network with SUID: "
			//				+ networkId);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					getResourceURI(), 
					NETWORK_VIEW_NOT_FOUND_ERROR, 
					"Network view does not exist for the network with SUID: " + networkId, 
					getResourceLogger(), null);
		}

		final CyNetworkView view = views.iterator().next();
		vmm.setVisualStyle(targetStyle, view);
		vmm.setCurrentVisualStyle(targetStyle);
		targetStyle.apply(view);
		view.updateView();

		return new MessageModel("Visual Style applied.");
	}

	@GET
	@Path("/fit/{networkId}")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(
		summary="Fit network to the window", 
		tags={CyRESTSwagger.CyRESTSwaggerConfig.NETWORK_VIEWS_TAG},
		description="Fit the first available Network View for the Network specified by the `networkId` parameter to the current window.")
	public MessageModel fitContent(
			@Parameter(description="SUID of the Network", required=true) @PathParam("networkId") Long networkId) {
		final CyNetwork network = getCyNetwork(NETWORK_NOT_FOUND_ERROR, networkId);

		Collection<CyNetworkView> views = this.networkViewManager
				.getNetworkViews(network);
		
		if (views.isEmpty()) {
			//throw new NotFoundException(
			//		"Network view does not exist for the network with SUID: "
			//				+ networkId);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					getResourceURI(), 
					NETWORK_VIEW_NOT_FOUND_ERROR, 
					"Network view does not exist for the network with SUID: " + networkId, 
					getResourceLogger(), null);
		}
		CyNetworkView view = views.iterator().next();
		TaskIterator fit = fitContent.createTaskIterator(view);
		try {
			fit.next().run(headlessTaskMonitor);
		} catch (Exception e) {
			//throw getError("Could not fit content.", e,
			//		Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					ALGORITHM_EXECUTION_ERROR, 
					"Could not fit content.", 
					getResourceLogger(), e);
		}
		return new MessageModel("Fit content success.");
	}

	@GET
	@Path("/edgebundling/{networkId}")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(
			summary="Apply Edge Bundling to a network", 
			tags={CyRESTSwagger.CyRESTSwaggerConfig.LAYOUTS_TAG},
			description="Apply edge bundling to the Network specified by the `networkId` parameter. Edge bundling is executed with default parameters; at present, optional parameters are not supported."
			)
	public MessageModel bundleEdge(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId) {
		final CyNetwork network = getCyNetwork(NETWORK_NOT_FOUND_ERROR, networkId);

		Collection<CyNetworkView> views = this.networkViewManager
				.getNetworkViews(network);
		if (views.isEmpty()) {
			//throw new NotFoundException(
			//		"Network view does not exist for the network with SUID: "
			//				+ networkId);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					getResourceURI(), 
					NETWORK_VIEW_NOT_FOUND_ERROR, 
					"Network view does not exist for the network with SUID: " + networkId, 
					getResourceLogger(), null);
		}
		final TaskIterator bundler = edgeBundler.getBundlerTF()
				.createTaskIterator(network);
		try {
			bundler.next().run(headlessTaskMonitor);
		} catch (Exception e) {
			//throw getError("Could not finish edge bundling.", e,
			//		Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					ALGORITHM_EXECUTION_ERROR, 
					"Could not finish edge bundling.", 
					getResourceLogger(), e);
		}

		return new MessageModel("Edge bundling success.");
	}

	@GET
	@Path("/clearalledgebends/{networkId}")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(
			summary="Clear all edge bends in a network", 
			tags={CyRESTSwagger.CyRESTSwaggerConfig.LAYOUTS_TAG},
			description="Clear all edge bends in the Network specified by the `networkId` parameter."
			)
	public MessageModel clearAllEdgeBends(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId) {
		final CyNetwork network = getCyNetwork(NETWORK_NOT_FOUND_ERROR, networkId);

		Collection<CyNetworkView> views = this.networkViewManager
				.getNetworkViews(network);
		if (views.isEmpty()) {
			//throw new NotFoundException(
			//		"Network view does not exist for the network with SUID: "
			//				+ networkId);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					getResourceURI(), 
					NETWORK_VIEW_NOT_FOUND_ERROR, 
					"Network view does not exist for the network with SUID: " + networkId, 
					getResourceLogger(), null);
		}
		final TaskIterator clearAllEdgeBendsTaskIterator = clearAllEdgeBends.getClearAllEdgeBendsTF()
				.createTaskIterator(views);
		try {
			clearAllEdgeBendsTaskIterator.next().run(headlessTaskMonitor);
		} catch (Exception e) {
			//throw getError("Could not finish edge bundling.", e,
			//		Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					ALGORITHM_EXECUTION_ERROR, 
					"Could not finish clearing all edge bends.", 
					getResourceLogger(), e);
		}

		return new MessageModel("Clear all edge bends success.");
	}
	
	@GET
	@Path("/layouts")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(
			operationId="layoutList",
			summary="Get all available Layout names", 
			tags={CyRESTSwagger.CyRESTSwaggerConfig.LAYOUTS_TAG},
			description="Returns all available layouts as a list of layout names.\n\n"
					+ "<h3>Important Note</h3>\n\n" 
					+"This <strong>does not include yFiles layout algorithms</strong>, due to license issues."
			)
	public Collection<String> getLayoutNames() {
		return layoutManager.getAllLayouts().stream()
			.map(layout->layout.getName()).filter(name -> !isYFiles(name))
			.collect(Collectors.toList());
	}


	
	@GET
	@Path("/styles")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(
			summary="Get list of all Visual Style names", 
			tags={CyRESTSwagger.CyRESTSwaggerConfig.VISUAL_STYLES_TAG},
			description="Returns a list of all Visual Style names. Style names may not be unique."
			)
	public Collection<String> getStyleNames() {
		return vmm.getAllVisualStyles().stream()
				.map(style->style.getTitle())
				.collect(Collectors.toList());
	}
	
	private static boolean isYFiles(String name) {
		return name.startsWith("com.yworks.yfiles.layout") || name.startsWith("yfiles.");
	}
	
	private void throw404ifYFiles(String algorithmName) {
		if (isYFiles(algorithmName)) {
			//throw getError("No such layout: " + algorithmName,
			//		new Exception("No such layout: " + algorithmName), Response.Status.NOT_FOUND);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					getResourceURI(), 
					ILLEGAL_Y_FILES_ACCESS_ERROR, 
					"No such layout: " + algorithmName, 
					getResourceLogger(), null);
		}
	}

	class EdgeBundlerImpl implements EdgeBundler {
    private final NetworkTaskFactory bundler;

    public EdgeBundlerImpl(final NetworkTaskFactory tf) {
      this.bundler = tf;
    }

    @Override
    public NetworkTaskFactory getBundlerTF() {
      return bundler;
    }

  }

  class ClearAllEdgeBendsImpl implements ClearAllEdgeBends {
    private final NetworkViewCollectionTaskFactory clearAllEdgeBendsTF;

    public ClearAllEdgeBendsImpl(final NetworkViewCollectionTaskFactory clearAllEdgeBendsTF) {
      this.clearAllEdgeBendsTF = clearAllEdgeBendsTF;
    }

    @Override
    public NetworkViewCollectionTaskFactory getClearAllEdgeBendsTF() {

      return clearAllEdgeBendsTF;
    }


  }

	
}
