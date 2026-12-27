package org.cytoscape.rest.internal.resource;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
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

import org.cytoscape.io.write.CyNetworkViewWriterFactory;
import org.cytoscape.io.write.CyWriter;
import org.cytoscape.model.CyNetwork;
import org.cytoscape.model.CyNetworkManager;
import org.cytoscape.model.CyTable;
import org.cytoscape.model.subnetwork.CyRootNetwork;
import org.cytoscape.model.subnetwork.CyRootNetworkManager;
import org.cytoscape.model.subnetwork.CySubNetwork;
import org.cytoscape.rest.internal.CyNetworkViewWriterFactoryManager;
import org.cytoscape.rest.internal.CyRESTConstants;
import org.cytoscape.rest.internal.datamapper.TableMapper;
import org.cytoscape.rest.internal.model.CountModel;
import org.cytoscape.rest.internal.model.CyColumnModel;
import org.cytoscape.rest.internal.model.CyTableWithRowsModel;
import org.cytoscape.rest.internal.model.UpdateTableModel;
import org.cytoscape.rest.internal.task.ResourceManager;
import org.cytoscape.rest.internal.serializer.TableModule;

import org.osgi.service.component.annotations.Component;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;

@Component(service = CollectionResource.class, property = { "osgi.jaxrs.resource=true" })
@Tag(name = CyRESTSwagger.CyRESTSwaggerConfig.COLLECTIONS_TAG)
@Path("/v1/collections")
public class CollectionResource extends AbstractResource {

	private ObjectMapper mapper = null;
	private TableMapper tableMapper = null;

	private static final String RESOURCE_URN = "collections";

	@Override
	public String getResourceURI() {
		return RESOURCE_URN;
	}
	
	private final static Logger logger = LoggerFactory.getLogger(CollectionResource.class);
	
	@Override
	public Logger getResourceLogger() {
		return logger;
	}
	
	public static final int INTERNAL_METHOD_ERROR = 1;
	public static final int SUB_NETWORK_NOT_FOUND_ERROR = 2;
	public static final int ROOT_NETWORK_NOT_FOUND_ERROR = 3;
	public static final int TABLE_NOT_FOUND_ERROR = 4;
	//public static final int NOT_FOUND_ERROR= 2;
	public static final int SERIALIZATION_ERROR = 5;
	public static final int CX_SERVICE_UNAVAILABLE_ERROR = 6;
	private static final int INVALID_PARAMETER_ERROR = 7;
	
	private static final String COLLECTION_ASCII_ART =
			"Cytoscape can contain multiple Root Networks, each with their own Sub-Networks\n```\n" + 
			"── Root Network 1\n" + 
			"   ├── Sub-Network A\n" + 
			"   └── Sub-Network B\n" + 
			"── Root Network 2\n" + 
			"   └── Sub-Network C\n" + 
			"```";
	
	private static final String TABLE_TYPE_DESCRIPTION = "The `default` table contains data relevant to a Root Network. The `shared` table contains data shared by all Sub-Networks of a Root Network.";
	
	private static final String TABLE_TYPE_NOTES_DESCRIPTION = "Root network tables, particularly the shared table accessible by specifying the `tableType` parameter as `shared`, are available through Collection operations, and are not normally accessible in other contexts.";
	
	public CollectionResource(ResourceManager manager) {
		super(manager);
		mapper = null;
		tableMapper = null;
	}

	@Reference
	private CyNetworkManager networkManager;

	@Reference
	private CyRootNetworkManager cyRootNetworkManager;

	public CollectionResource() {
		super();
		mapper = new ObjectMapper();
		this.tableMapper = new TableMapper();
		this.mapper.registerModule(new TableModule());
	}

	@Reference
	protected void init(ResourceManager manager) {
		super.init(manager);
	}

	/*
	public void init(ResourceManager manager) {
		logger.debug("CollectionResource init");
		super.manager = manager;
		this.tableMapper = new TableMapper();
		this.mapper.registerModule(new TableModule());
		this.networkManager = getService(CyNetworkManager.class);
		this.cyRootNetworkManager = getService(CyRootNetworkManager.class);
	}
	*/

	private final Set<CyRootNetwork> getRootNetworks() {
		return networkManager.getNetworkSet().stream().map(net -> cyRootNetworkManager.getRootNetwork(net))
				.collect(Collectors.toSet());
	}

	/**
	 * Returns the root network for the SUID.
	 * @param suid
	 * @return
	 */
	private final CyRootNetwork getRootNetwork(final Long suid) {
		final Set<CyRootNetwork> roots = getRootNetworks();
		for (final CyRootNetwork root : roots) {
			if (root.getSUID().equals(suid)) {
				return root;
			}
		}
		return null;
	}

	private final Response getResponse(final Object val) {
		String result = null;
		try {
			result = mapper.writeValueAsString(val);
		} catch (Exception e) {
			//throw getError("Could not serialize result: " + val, e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					SERIALIZATION_ERROR, 
					"Could not serialize result: " + val, 
					getResourceLogger(), e);
		}
		return Response.ok(result).build();

	}

	@GET
	@Path("/count")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get a count of all root networks.", description="Returns a count of all root networks.")
	public CountModel getCollectionCount() {
		return new CountModel((long) getRootNetworks().size());
	}

	@GET
	
	@Produces(MediaType.APPLICATION_JSON + "; charset=UTF-8")
	@Operation(summary="Get one or all root networks.", description="Returns all Root Networks as an array of SUIDs.\n\n"
			+ "If a valid Sub-Network SUID is specified in the `subsuid` parameter, the list will contain only the SUID of that Sub-Network's Root Network.")
	public Collection<Long> getCollectionsAsSUID(
			@Parameter(description="Sub-Network SUID. If this parameter is used, the Root Network of this Sub-Network will be returned.\n\n" + COLLECTION_ASCII_ART, required=false) @QueryParam("subsuid") Long subsuid) {
		if(subsuid == null) {
			// Return all collection SUIDs
			return getRootNetworks().stream().map(root -> root.getSUID()).collect(Collectors.toSet());
		} else {
			// Return parent collection's SUID
			final CyNetwork subnetwork = networkManager.getNetwork(subsuid);
			if(subnetwork == null) {
				//throw new NotFoundException();
				throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
						getResourceURI(), 
						SUB_NETWORK_NOT_FOUND_ERROR, 
						"Could not find Network with SUID: " + subsuid, 
						getResourceLogger(), null);
			}
			
			final CyRootNetwork root = cyRootNetworkManager.getRootNetwork(subnetwork);
			if(root == null) {
				//throw new NotFoundException();
				throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
						getResourceURI(), 
						ROOT_NETWORK_NOT_FOUND_ERROR, 
						"Could not find Root Network for Network with SUID: " + subsuid, 
						getResourceLogger(), null);
			} else {
				final List<Long> rootId = new ArrayList<>();
				rootId.add(root.getSUID());
				
				return rootId;
			}
		}
	}

	@GET
	@Path("/{networkId}.cx")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get a collection as CX", description="Returns a Root Network or Sub-Network in [CX format]("+CyRESTConstants.CX_FILE_FORMAT_LINK+").\n\nIf the `networkId` parameter is a Root Network, this returns that Root Network.\n\nIf the `networkId` parameter is a Sub-Network, this returns the Root Retwork that contains that Sub-Network.")
	public Response getCollectionAsCx(
			@Parameter(description="Root Network or Sub-Network SUID. \n\n" + COLLECTION_ASCII_ART) @PathParam("networkId") Long networkId) {
		return getCX(networkId);
	}

	/**
	 * The below is literally an exact copy of getCollectionAsCx, and as such is hidden from Swagger
	 * using the hidden=true field in ApiOperation. It should still remain an endpoint to maintain API.
	 * @param networkId
	 * @return
	 */
	@GET
	@Path("/{networkId}")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get a collection", description="", hidden=true)
	public Response getCollection(
			@Parameter(description="Network SUID") @PathParam("networkId") Long networkId) {
		return getCX(networkId);
	}

	@GET
	@Path("/{networkId}/subnetworks")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get SubNetworks", description="Returns a list of SUIDs representing Sub-Networks that belong to the Root Network specified by the `networkId` parameter.")
	public Collection<Long> getSubnetworks(
			@Parameter(description="Root Network SUID\n\n" + COLLECTION_ASCII_ART) @PathParam("networkId") Long networkId
			) {
		final CyRootNetwork root = getRootNetwork(networkId);
		final List<CySubNetwork> subnetworks = root.getSubNetworkList();
		final Set<Long> subnetIds = subnetworks.stream().map(subNet -> subNet.getSUID()).collect(Collectors.toSet());

		return subnetIds;
	}

	@GET
	@Path("/{networkId}/tables")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get Tables in a Root Network", 
	           description="Returns a collection of tables belonging to the Root Network specified by the `networkId` parameter. ", 
	           responses = {
								@ApiResponse(responseCode = "200", description = "List of tables with rows", 
			                       content = { @Content(schema = @Schema(type="array", implementation=CyTableWithRowsModel.class))})
	})
	public Response getRootTables(
			@Parameter(description="Root Network SUID\n\n" + COLLECTION_ASCII_ART) @PathParam("networkId") Long networkId) {
		final CyRootNetwork root = getRootNetwork(networkId);
		final CyTable table = root.getDefaultNetworkTable();
		final CyTable shared = root.getSharedNetworkTable();
		final Set<CyTable> tables = new HashSet<>();
		tables.add(shared);
		tables.add(table);
		
		return getResponse(tables);
	}
	
	@GET
	@Path("/{networkId}/tables/{tableType}")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get a specific Table in a Root Network", 
	  responses = {
			@ApiResponse(responseCode = "200", description = "Table with rows", 
			             content = { @Content(schema = @Schema(implementation=CyTableWithRowsModel.class))})
	  },
		description="Returns either the `default` or `shared` table from the Root Network specified by the `networkId` parameter.\n\n" + TABLE_TYPE_NOTES_DESCRIPTION)
	public Response getRootTable(
			@Parameter(description="Root Network SUID\n\n" + COLLECTION_ASCII_ART) @PathParam("networkId") Long networkId,
			@Parameter(description=TABLE_TYPE_DESCRIPTION, 
			           content=@Content(
				            schema=@Schema(allowableValues={"default","shared"})))
			            @PathParam("tableType") String tableType) {
		return getResponse(getTable(networkId, tableType));
	}
	
	@DELETE
	@Path("/{networkId}/tables/{tableType}/columns/{columnName}")
	@Operation(summary="Delete a column", description="Deletes the column specified by the `columnName` parameter from the table specified the `tableType` parameter in the Root Network specified by the `networkId` parameter.\n\n"  + TABLE_TYPE_NOTES_DESCRIPTION)
	public Response deleteColumn(
			@Parameter(description="Root Network SUID\n\n" + COLLECTION_ASCII_ART) @PathParam("networkId") Long networkId, 
			@Parameter(description=TABLE_TYPE_DESCRIPTION, 
			           content=@Content(
				            schema=@Schema(allowableValues={"default","shared"})))
			            @PathParam("tableType") String tableType,
			@Parameter(description="Column Name") @PathParam("columnName") String columnName) {
		
		final CyTable table = getTable(networkId, tableType);
		if (table != null) {
			try {
				table.deleteColumn(columnName);
			} catch(Exception e) {
				//throw getError("Could not delete column: " + columnName, e, Response.Status.INTERNAL_SERVER_ERROR);
				throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
						getResourceURI(), 
						INTERNAL_METHOD_ERROR, 
						"Could not delete column: " + columnName, 
						getResourceLogger(), e);
			}
			return Response.ok().build();
		} else {
			//throw getError("No such table type: " + tableType, 
			//		new NullPointerException(), Response.Status.NOT_FOUND);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					getResourceURI(), 
					TABLE_NOT_FOUND_ERROR, 
					"No such Table type: " + tableType, 
					getResourceLogger(), null);
		}
	}
	
	@GET
	@Path("/{networkId}/tables/{tableType}/columns")
	@Operation(summary="Get a list of columns for a Root Network table", 
	           description="Return a list of the columns in the table specified by the `tableType` parameter in the Root Network specified by the `networkId` parameter.\n\n"  + TABLE_TYPE_NOTES_DESCRIPTION, 
	           responses = {
								@ApiResponse(responseCode = "200", description = "List of columns", 
			                       content = { @Content(schema = @Schema(type="array", implementation=CyColumnModel.class))})
	})
	public Response getColumns(
			@Parameter(description="Root Network SUID\n\n" + COLLECTION_ASCII_ART) @PathParam("networkId") Long networkId, 
			@Parameter(description=TABLE_TYPE_DESCRIPTION, 
			           content=@Content(
				            schema=@Schema(allowableValues={"default","shared"})))
			            @PathParam("tableType") String tableType) {
		final CyTable table = getTable(networkId, tableType);
		
		try {
			final String result = this.serializer.serializeColumns(table.getColumns());
			return Response.ok(result).build();
		} catch (Exception e) {
			//throw getError("Could not serialize column names.", 
			//		e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					SERIALIZATION_ERROR, 
					"Could not serialize column names.", 
					getResourceLogger(), null);
		}
	}
	
	private final CyTable getTable(Long networkId, final String tableType) {
		final CyRootNetwork root = getRootNetwork(networkId);
		if(tableType.equals("default")) {
			return root.getDefaultNetworkTable();
		} else if(tableType.equals("shared")) {
			return root.getSharedNetworkTable();
		} else {
			return null;
		}
	}
	
	@PUT
	@Path("/{networkId}/tables/{tableType}")
	@Consumes(MediaType.APPLICATION_JSON)
	@Operation(summary="Update table values", description="Updates the values in a table. New columns will be created if they do not exist in the target table.\n\n"  + TABLE_TYPE_NOTES_DESCRIPTION)
	@RequestBody(description="The data with which to update the table.", required=true, content = 
							 @Content(schema=@Schema(type = "array", implementation=UpdateTableModel.class)))
	public Response updateTable(
			@Parameter(description="Root Network SUID\n\n" + COLLECTION_ASCII_ART) @PathParam("networkId") Long networkId, 
			@Parameter(description=TABLE_TYPE_DESCRIPTION, 
			           content=@Content(
				            schema=@Schema(allowableValues={"default","shared"})))
			            @PathParam("tableType") String tableType,
			@Parameter(hidden=true) final InputStream is) {
		final CyTable table = getTable(networkId, tableType);
		if(table == null) {
			//throw getError("No such table type", new NullPointerException(), Response.Status.NOT_FOUND);
			throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
					getResourceURI(), 
					TABLE_NOT_FOUND_ERROR, 
					"No such Table type: " + tableType, 
					getResourceLogger(), null);
		}
		JsonNode rootNode = null;
		try {
			rootNode = mapper.readValue(is, JsonNode.class);
			
		} catch (Exception e) {
			//throw getError("Could not parse the input JSON for updating table because: " + e.getMessage(), 
			//		e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					INVALID_PARAMETER_ERROR, 
					"Could not parse the input JSON", 
					getResourceLogger(), e);
		}
		try {
			tableMapper.updateTableValues(rootNode, table);
		} catch (IllegalArgumentException e) {
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
				RESOURCE_URN, 
				INVALID_PARAMETER_ERROR, 
				e.getMessage(), 
				logger, e);
		} catch (TableMapper.ColumnNotFoundException e) {
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
				RESOURCE_URN, 
				INVALID_PARAMETER_ERROR, 
				e.getMessage(), 
				logger, e);
		}
		return Response.ok().build();
	}

	private final Response getCX(final Long networkId) {
		
		final CyNetworkViewWriterFactory cxWriterFactory = 
				manager.getViewWriterFactoryManager().getFactory(CyNetworkViewWriterFactoryManager.CX_WRITER_ID);
		
		if (cxWriterFactory == null) {
			//throw getError("CX writer is not supported.  Please install CX Support App to use this API.",
			//		new RuntimeException(), Status.NOT_IMPLEMENTED);
			throw this.getCIWebApplicationException(Status.SERVICE_UNAVAILABLE.getStatusCode(), 
					getResourceURI(), 
					CX_SERVICE_UNAVAILABLE_ERROR, 
					"No CX Writer available. Please install CX Support App to use this API.", 
					getResourceLogger(), null);
		}
		
		CyRootNetwork root = null;

		if (!getCollectionsAsSUID(null).contains(networkId)) {
			// This is not a root network
			// Try find one
			final CyNetwork subNet = networkManager.getNetwork(networkId);
			if (subNet == null) {
				//throw getError("No such network: " + networkId, new IllegalArgumentException("Network does not exist"),
				//		Response.Status.NOT_FOUND);
				throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
						getResourceURI(), 
						SUB_NETWORK_NOT_FOUND_ERROR, 
						"Network not found: "+ networkId, 
						getResourceLogger(), null);
			}
			root = cyRootNetworkManager.getRootNetwork(subNet);

		} else {
			root = getRootNetwork(networkId);
			if (root == null) {
				//throw getError("No such Collection: " + networkId,
				//		new IllegalArgumentException("Collection does not exist"), Response.Status.NOT_FOUND);
				throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
						getResourceURI(), 
						ROOT_NETWORK_NOT_FOUND_ERROR, 
						"Collection not found: "+ networkId, 
						getResourceLogger(), null);
			}
		}
		return Response.ok(getNetworkViewsAsCX(root)).build();
	}

	private final String getNetworkViewsAsCX(final CyRootNetwork root) {
		final CyNetworkViewWriterFactory cxWriterFactory = 
				manager.getViewWriterFactoryManager().getFactory(CyNetworkViewWriterFactoryManager.CX_WRITER_ID);
		
		final ByteArrayOutputStream stream = new ByteArrayOutputStream();
		CyWriter writer = cxWriterFactory.createWriter(stream, root.getSubNetworkList().get(0));
		String jsonString = null;
		try {
			writer.run(null);
			jsonString = stream.toString("UTF-8");
			stream.close();
		} catch (Exception e) {
			//throw getError("Failed to serialize network into CX: " + root, e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					SERIALIZATION_ERROR, 
					"Failed to serialize network into CX: " + root, 
					getResourceLogger(), e);
		}
		return jsonString;
	}
}
