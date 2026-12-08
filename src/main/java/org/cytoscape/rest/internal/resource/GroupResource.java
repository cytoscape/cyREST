package org.cytoscape.rest.internal.resource;

import java.io.IOException;
import java.io.InputStream;
import java.util.Set;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import org.osgi.service.component.annotations.Reference;

import org.cytoscape.group.CyGroup;
import org.cytoscape.group.CyGroupFactory;
import org.cytoscape.group.CyGroupManager;
import org.cytoscape.model.CyNetwork;
import org.cytoscape.rest.internal.datamapper.GroupMapper;
import org.cytoscape.rest.internal.model.CountModel;
import org.cytoscape.rest.internal.model.GroupModel;
import org.cytoscape.rest.internal.model.GroupSUIDModel;
import org.cytoscape.rest.internal.model.NewGroupParameterModel;
import org.cytoscape.rest.internal.serializer.GroupModule;
import org.cytoscape.rest.internal.task.ResourceManager;

import org.osgi.service.component.annotations.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.core.JsonProcessingException;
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
import io.swagger.v3.oas.annotations.tags.Tag;

@Component(service = GroupResource.class, property = { "osgi.jaxrs.resource=true" })
@Path("/v1/networks/{networkId}/groups")
@Tag(name = CyRESTSwagger.CyRESTSwaggerConfig.GROUPS_TAG)
public class GroupResource extends AbstractResource {

	private static final String RESOURCE_URN = "networks:groups";

	@Override
	public String getResourceURI() {
		return RESOURCE_URN;
	}
	
	private final static Logger logger = LoggerFactory.getLogger(GroupResource.class);
	
	@Override
	public Logger getResourceLogger() {
		return logger;
	}

	private static final int NETWORK_NOT_FOUND_ERROR= 1;
	private static final int GROUP_NOT_FOUND_ERROR = 2;
	public static final int  SERIALIZATION_ERROR = 3;
	private static final int INVALID_PARAMETER_ERROR = 4;
	public static final int INTERNAL_METHOD_ERROR = 5;
	
	private final GroupMapper mapper;

	@Reference
	private CyGroupFactory groupFactory;

	@Reference
	private CyGroupManager groupManager;

	public GroupResource() {
		this.mapper = new GroupMapper();
	}

	@Reference
	protected void init(ResourceManager manager) {
		super.init(manager);
	}

	/*
	public void init(ResourceManager manager) {
		super.init(manager);
		this.groupFactory = getService(CyGroupFactory.class);
		this.groupManager = getService(CyGroupManager.class);
	}
	*/

	@GET
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get all groups in the network",
			description="Returns a list of all the groups in the network specified by the `networkId` parameter.",
			responses = {
					@ApiResponse(responseCode = "200", description = "Groups in network", 
			             		 content = { @Content(schema = @Schema(implementation=GroupModel.class))})
	})
	public String getAllGroups(
			@Parameter(description="Network SUID") @PathParam("networkId") Long networkId) {
		final CyNetwork network = getCyNetwork(NETWORK_NOT_FOUND_ERROR, networkId);
		final Set<CyGroup> groups = groupManager.getGroupSet(network);
		try {
			ObjectMapper groupMapper = new ObjectMapper();
			groupMapper.registerModule(new GroupModule(network));
			return groupMapper.writeValueAsString(groups);
		} catch (JsonProcessingException e) {
			//throw getError("Could not serialize groups.", e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					SERIALIZATION_ERROR, 
					"Could not serialize groups.", 
					getResourceLogger(), e);
		}
	}


	@GET
	@Path("/count")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Get number of groups in the network",
		         description="Returns the number of groups in the network"
			)
	public CountModel getGroupCount(
			@Parameter(description="Network SUID")@PathParam("networkId") Long networkId) {
		final CyNetwork network = getCyNetwork(NETWORK_NOT_FOUND_ERROR, networkId);
		return new CountModel(Integer.valueOf(groupManager.getGroupSet(network).size()).longValue());
	}

	@GET
	@Path("/{groupNodeId}")
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary = "Get a group by SUID",
		description="Returns the group specified by the `groupNodeId` and `networkId` parameters.",
		responses = {
					@ApiResponse(responseCode = "200", description = "Groups for designated SUID", 
			    		         content = { @Content(array = @ArraySchema(schema = @Schema(implementation=GroupModel.class)))})
	})
	public String getGroup(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId, 
			@Parameter(description="SUID of the Node representing the Group") @PathParam("groupNodeId") Long groupNodeId) {
		final CyNetwork network = getCyNetwork(NETWORK_NOT_FOUND_ERROR, networkId);
		final CyGroup group = getGroupById(networkId, groupNodeId);
		try {
			ObjectMapper groupMapper = new ObjectMapper();
			groupMapper.registerModule(new GroupModule(network));
			return groupMapper.writeValueAsString(group);
		} catch (JsonProcessingException e) {
			//throw getError("Could not serialize Group.", e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					SERIALIZATION_ERROR, 
					"Could not serialize group.", 
					getResourceLogger(), e);
		}
	}

	@DELETE
	
	@Operation(summary="Delete all groups in the network",
			description="Deletes all groups in the network specified by `networkId` parameter. The nodes and edges that the groups contained will remain present in the network, however the nodes used to identify the Groups will be deleted.")
	public void deleteAllGroups(
			@Parameter(description = "SUID of the Network") @PathParam("networkId") Long networkId) {
		final CyNetwork network = getCyNetwork(NETWORK_NOT_FOUND_ERROR, networkId);
		final Set<CyGroup> groups = groupManager.getGroupSet(network);
		try {
			for (final CyGroup group : groups) {
				groupManager.destroyGroup(group);
			}
		} catch (Exception e) {
			//throw getError("Could not delete group.", e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					INTERNAL_METHOD_ERROR, 
					"Could not delete group.", 
					getResourceLogger(), e);
		}
	}

	@DELETE
	@Path("/{groupNodeId}")
	@Operation(summary="Delete a group", 
			description="Deletes the group specified by the `groupNodeId` and `networkId` parameters. The nodes and edges that the group contained will remain present in the network, however the node used to identify the Group will be deleted.")
	public void deleteGroup(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId, 
			@Parameter(description="SUID of the Node representing the Group")@PathParam("groupNodeId") Long groupNodeId) {
		final CyGroup group = getGroupById(networkId, groupNodeId);
		try {
			groupManager.destroyGroup(group);
		} catch (Exception e) {
			//throw getError("Could not delete group.", e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					INTERNAL_METHOD_ERROR, 
					"Could not delete group.", 
					getResourceLogger(), e);
		}
	}

	@GET
	@Path("/{groupNodeId}/expand")
	@Operation(summary="Expand group",
			description="Expands the group specified by the `groupNodeId` and `networkId` parameters.",
			responses={
			  @ApiResponse(responseCode = "204", description = "Group expanded"),
			  @ApiResponse(responseCode = "500", description = "Failed to expand group")
			}
	) 
	public Response expandGroup(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId, 
			@Parameter(description="SUID of the Node representing the Group") @PathParam("groupNodeId") Long groupNodeId) {
		return toggle(networkId, groupNodeId, false);
	}

	@GET
	@Path("/{groupNodeId}/collapse")
	@Operation(summary="Collapse group",
			description="Collapses the group specified by the `groupNodeId` and `networkId` parameters.",
			responses={
			  @ApiResponse(responseCode = "204", description = "Group collapsed"),
			  @ApiResponse(responseCode = "500", description =  "Failed to collapse group")
	}) 
	public Response collapseGroup(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId, 
			@Parameter(description="SUID of the Node representing the Group") @PathParam("groupNodeId") Long groupNodeId) {
		return toggle(networkId, groupNodeId, true);
	}

	private final Response toggle(final Long networkId, final Long suid, boolean collapse) {
		final CyGroup group = getGroupById(networkId, suid);
		final CyNetwork network = getCyNetwork(NETWORK_NOT_FOUND_ERROR, networkId);
		try {
			if (collapse) {
				group.collapse(network);
			} else {
				group.expand(network);
			}
		} catch (Exception e) {
			//throw getError("Could not toggle group state. Collapse: " + collapse, e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					INTERNAL_METHOD_ERROR, 
					"Could not toggle group state. State: " + collapse, 
					getResourceLogger(), e);
		}
		return Response.noContent().build();
	}

	private final CyGroup getGroupById(final Long networkId, final Long suid) {
	
		final CyNetwork network = getCyNetwork(NETWORK_NOT_FOUND_ERROR, networkId);
	
		//Fun fact: we need to scan the group set to get the group from an SUID, because an un-collapsed group node 
		//won't be found in the the network. This works whether the group is collapsed or not. 
		Set<CyGroup> groupSet = groupManager.getGroupSet(network);
		
		for (CyGroup group : groupSet) {
			if (group.getGroupNode().getSUID().longValue() == suid.longValue()) {
				return group;
			}
		}
		//throw new NotFoundException("Could not find group.");
		throw this.getCIWebApplicationException(Status.NOT_FOUND.getStatusCode(), 
				getResourceURI(), 
				GROUP_NOT_FOUND_ERROR, 
				"Could not find group.", 
				getResourceLogger(), null);
	}

	@POST
	@Consumes(MediaType.APPLICATION_JSON)
	@Produces(MediaType.APPLICATION_JSON)
	@Operation(summary="Create a new group",
		description="Create a new group in the network specified by the parameter `networkId`. The contents are specified the message body.",
		responses = {
					@ApiResponse(responseCode = "200", description = "SUID of new group", 
			    		         content = { @Content(array = @ArraySchema(schema = @Schema(implementation=GroupSUIDModel.class)))})
	})
	@RequestBody(description="New Group name and contents", required=true, content = 
							 @Content(schema=@Schema(implementation=NewGroupParameterModel.class)))
	public String createGroup(
			@Parameter(description="SUID of the Network") @PathParam("networkId") Long networkId, 
			@Parameter(hidden=true) final InputStream is) {
		final CyNetwork network = getCyNetwork(NETWORK_NOT_FOUND_ERROR, networkId);
		final ObjectMapper objMapper = new ObjectMapper();

		JsonNode rootNode = null;
		try {
			rootNode = objMapper.readValue(is, JsonNode.class);
		} catch (IOException ex) {
			//throw getError("Could not create JSON root node.", ex, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					INVALID_PARAMETER_ERROR, 
					"Could not create JSON root node.", 
					getResourceLogger(), ex);
		}
		try {
			final CyGroup newGroup = mapper.createGroup(rootNode, groupFactory, network);
			return getNumberObjectString(SERIALIZATION_ERROR, "groupSUID", newGroup.getGroupNode().getSUID());
		} catch (Exception e) {
			//throw getError("Could not create group.", e, Response.Status.INTERNAL_SERVER_ERROR);
			throw this.getCIWebApplicationException(Status.INTERNAL_SERVER_ERROR.getStatusCode(), 
					getResourceURI(), 
					INTERNAL_METHOD_ERROR, 
					"Error creating group.", 
					getResourceLogger(), e);
		}
	}
}
