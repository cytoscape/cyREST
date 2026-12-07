package org.cytoscape.rest.internal.resource;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;

import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
// import jakarta.ws.rs.core.MediaType;

import org.osgi.service.component.annotations.Reference;

import org.cytoscape.application.CyApplicationManager;
import org.cytoscape.ci.CISwaggerConstants;
import org.cytoscape.ci.model.CIError;
import org.cytoscape.ci.model.CIResponse;
import org.cytoscape.command.AvailableCommands;
import org.cytoscape.event.CyEventHelper;
import org.cytoscape.model.CyNetwork;
import org.cytoscape.model.CyNetworkFactory;
import org.cytoscape.model.CyNetworkManager;
import org.cytoscape.model.CyTable;
import org.cytoscape.model.SavePolicy;
import org.cytoscape.view.model.CyNetworkView;
import org.cytoscape.view.model.CyNetworkViewFactory;
import org.cytoscape.view.model.CyNetworkViewManager;
import org.cytoscape.work.util.ListMultipleSelection;
import org.cytoscape.work.util.ListSingleSelection;

import org.cytoscape.rest.internal.CyRESTConstants;
import org.cytoscape.rest.internal.commands.resources.CommandResource;
import org.cytoscape.rest.internal.task.AutomationAppTracker;
import org.cytoscape.rest.internal.task.ResourceManager;
import org.cytoscape.rest.internal.task.SwaggerResourceTracker;
import org.osgi.framework.BundleContext;
import org.osgi.service.component.annotations.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.annotations.ExternalDocumentation;
import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.servers.Server;
import io.swagger.v3.oas.integration.OpenApiConfigurationException;
import io.swagger.v3.oas.integration.SwaggerConfiguration;
import io.swagger.v3.oas.integration.api.OpenApiReader;
import io.swagger.v3.jaxrs2.integration.JaxrsAnnotationScanner;
import io.swagger.v3.jaxrs2.integration.JaxrsOpenApiContextBuilder;
import io.swagger.v3.jaxrs2.integration.resources.OpenApiResource;
import io.swagger.v3.jaxrs2.Reader;
import io.swagger.v3.jaxrs2.ReaderListener;
// import io.swagger.v3.oas.models.HttpMethod; -- use method attribute in @Operation

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.PathItem.HttpMethod;
import io.swagger.v3.oas.models.Paths;

// import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.BooleanSchema;
import io.swagger.v3.oas.models.media.ByteArraySchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.NumberSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.tags.Tag;


@Component(service = CyRESTCommandSwagger.class, property = { "osgi.jaxrs.resource=true" })
@Path("/v1/commands/swagger.json")
public class CyRESTCommandSwagger extends AbstractResource {
	private static final String RESOURCE_URN = "commands:swagger";

	@Override
	public String getResourceURI() {
		return RESOURCE_URN;
	}
	
	private static final Logger logger = LoggerFactory.getLogger(CyRESTCommandSwagger.class);
	
	@Override
	public Logger getResourceLogger() {
		return logger;
	}
	
	private String swaggerDefinition;


	private static final String SWAGGER_INFO_DESCRIPTION = "An API to offer access to Cytoscape command line commands through a REST-like service."
			+ "\n\nIn Cytoscape 3.6, this section is upgraded with support for POST access to Cytoscape commands, offering enhanced documentation as well as JSON output for some commands. **The JSON currently provided by commands in this release may be expanded or revised in future releases.**"
			+ "\n\nAll commands are still available via GET requests, the syntax of which is described in the [Command resources](#!/Commands).\n\n";

	AutomationAppTracker appTracker;

	@Reference
	protected AvailableCommands available;

	@Reference
	protected CyEventHelper cyEventHelper;

	@Reference
	protected CyApplicationManager applicationManager;

	@Reference
	protected CyNetworkManager networkManager;

	@Reference
	protected CyNetworkFactory networkFactory;

	@Reference
	protected CyNetworkViewManager networkViewManager;

	@Reference
	protected CyNetworkViewFactory networkViewFactory;

	private Schema ciResponseModel;

	public CyRESTCommandSwagger() {
		super();
	}

	@Reference
	protected void init(ResourceManager manager) {
		super.init(manager);
		appTracker = manager.getAutomationAppTracker();

		updateSwagger();
	}

	protected void updateSwagger() {
		swaggerDefinition = null;
	}

	public boolean isSwaggerDefinitionNull() {
		return (swaggerDefinition == null);
	}

	protected void buildSwagger() {

		String automationAppReport = appTracker.getMarkdownReport(); 

		Map<String, Schema> ciResponseModels = ModelConverters.getInstance().read(CIResponse.class);
		ciResponseModel = ciResponseModels.get("CIResponse");

		// Add our two declarative classes
		Set<Class<?>> classes = new HashSet<Class<?>>();
		Set<String> classNames = new HashSet<String>();
		classes.add(CommandResource.class);
		classNames.add(CommandResource.class.toString());

		classes.add(CyRESTCommandSwaggerConfig.class);
		classNames.add(CyRESTCommandSwaggerConfig.class.toString());

		OpenAPI openAPI = new OpenAPI()
				.info(new io.swagger.v3.oas.models.info.Info()
						.title("CyREST Command API")
						.description(SWAGGER_INFO_DESCRIPTION + automationAppReport))
				.servers(Collections.singletonList(new io.swagger.v3.oas.models.servers.Server().url(ResourceManager.HOST + ":" + manager.getCyRESTPort())));

		SwaggerConfiguration oasConfiguration = new SwaggerConfiguration()
				.openAPI(openAPI)
				.resourcePackages(classNames)
				.prettyPrint(true);

		try {
			new JaxrsOpenApiContextBuilder()
				.openApiConfiguration(oasConfiguration)
				.buildContext(true);
		} catch (OpenApiConfigurationException e) {
			logger.warn("Unable to build the OpenAPI context", e);
		}

		Reader reader = new Reader(openAPI);

		for (Class<?> clazz: classes) {
			reader.read(clazz, "", null, false, null, null, new LinkedHashSet<String>(), new ArrayList<Parameter>(), new HashSet<Class<?>>());
		}

		openAPI = reader.getOpenAPI();

		addCommandPaths(openAPI);

		// serialization of the Swagger definition
		try 
		{
			ObjectMapper mapper = Json.mapper();
			this.swaggerDefinition = mapper.writeValueAsString(openAPI);
		} catch (JsonProcessingException e) {
			e.printStackTrace();
			throw new RuntimeException(e);
		}

	}

	/**
	 * Scans the AvailableCommands service, translates available commands and
	 * parameters into their Swagger annotation equivalents, and adds them to the
	 * passed Swagger instance.
	 * 
	 * @param swagger
	 */
	private void addCommandPaths(OpenAPI openAPI) {
	
		if (available != null) {

			boolean resetNetwork = setCurrentNetwork();
			boolean resetView = setCurrentNetworkView();
			try {
				for (String namespace : available.getNamespaces()) {
					for (String command : available.getCommands(namespace)) {
						PathItem testPath = new PathItem();
						Operation operation = new Operation()
							.summary(available.getDescription(namespace, command))
							.tags(Collections.singletonList(namespace))
							.operationId(namespace + "/" + command)
						  .description(available.getLongDescription(namespace, command) + "\n\n_App: "
								+ appTracker.getCommandSourceApp(namespace, command) + "_")
							.responses(new ApiResponses());


						ApiResponse response = new ApiResponse();
						response.setDescription("successful operation");

						boolean isJSONCapable = setSuccessfulResponse(namespace, command, available, response);

						if (isJSONCapable) {
							setPostParameters(namespace, command, available, operation);
							response.setContent(new Content()
									.addMediaType(jakarta.ws.rs.core.MediaType.APPLICATION_JSON, null));
							operation.getResponses().addApiResponse("200", response);
							testPath.setPost(operation);
						} else {
							setGetParameters(namespace, command, available, operation);
							response.setContent(new Content()
									.addMediaType(jakarta.ws.rs.core.MediaType.APPLICATION_JSON, null));
							operation.getResponses().addApiResponse("200", response);
							testPath.setGet(operation);
						}

						openAPI.path("/v1/commands/" + namespace + "/" + command, testPath);
					}
				}
			} finally {
				resetCurrentNetworkView(resetView);
				resetCurrentNetwork(resetNetwork);
			}

		} else {
			logger.error("CyRESTCommandSwagger availableCommands is null");
		}
	}

	/**
	 * 
	 * @return true if this command returns JSON.
	 */
	private boolean setSuccessfulResponse(String namespace, String command, AvailableCommands available,
			ApiResponse response) {

		boolean isJSONCapable = available.getSupportsJSON(namespace, command);

		if (isJSONCapable) {

			String jsonExample = available.getExampleJSON(namespace, command);

			ObjectSchema objectProperty = new ObjectSchema();

			ObjectMapper objectMapper = new ObjectMapper();
			objectProperty.setProperties(ciResponseModel.getProperties());
			JsonNode jsonNode;
			try {
				jsonNode = objectMapper.readValue(
						CommandResource.getJSONResponse(Arrays.asList(jsonExample), new ArrayList<CIError>(), null),
						JsonNode.class);
				if (!containsNull(jsonNode)) {
					objectProperty.setExample(jsonNode);
				} else {
					reportJSONExampleError(
							new Exception("Swagger Definition Contained a null value: "
									+ objectMapper.writeValueAsString(jsonNode)),
							namespace, command, "Invalid for Swagger (JSON contained null)", objectMapper,
							objectProperty);
				}
			} catch (JsonParseException e) {
				reportJSONExampleError(e, namespace, command, "JsonParseException", objectMapper, objectProperty);
			} catch (JsonMappingException e) {
				reportJSONExampleError(e, namespace, command, "JsonMappingException", objectMapper, objectProperty);
			} catch (IOException e) {
				reportJSONExampleError(e, namespace, command, "IOException", objectMapper, objectProperty);
			}
			response.setContent(new Content().addMediaType("object",new MediaType().schema(objectProperty)));
		} else {
			StringSchema stringProperty = new StringSchema();
			stringProperty.setName("noName");
			response.setContent(new Content().addMediaType("string",new MediaType().schema(stringProperty)));
		}
		return isJSONCapable;
	}

	private void reportJSONExampleError(Throwable e, String namespace, String command, String string,
			ObjectMapper objectMapper, ObjectSchema objectProperty) {
		logger.error("Error creating json example for " + namespace + " " + command + " : " + string, e);
		JsonNode jsonNode;
		try {
			jsonNode = objectMapper.readValue("\"ERROR. Example could not be included: " + string + "\"",
					JsonNode.class);
			objectProperty.setExample(jsonNode);
		} catch (JsonParseException e1) {
			e1.printStackTrace();
		} catch (JsonMappingException e1) {
			e1.printStackTrace();
		} catch (IOException e1) {
			e1.printStackTrace();
		}

	}

	private void setGetParameters(String namespace, String command, AvailableCommands available, Operation operation) {
		for (String argumentName : available.getArguments(namespace, command)) {
			Parameter parameter = new Parameter().in("query").name(argumentName);

			String javaType = available.getArgType(namespace, command, argumentName).toString();

			String longDescription = available.getArgLongDescription(namespace, command, argumentName);
			if (longDescription == null || longDescription.length() == 0) {
				String description = available.getArgDescription(namespace, command, argumentName);
				if (description != null && description.length() > 0) {
					longDescription = description;
				} else {
					longDescription = "";
				}
			}

			if (longDescription.length() > 0) {
				longDescription += "\n\n";
			}

			longDescription += "Java Type:\n\n ``` " + javaType + " ```";

			parameter.setDescription(longDescription);

			String example = available.getArgExampleStringValue(namespace, command, argumentName);
			if (example != null && example.length() > 0) {
				parameter.setExample(example);
			}

			Class<?> typeClass = available.getArgType(namespace, command, argumentName);
			parameter.setSchema(setParameterTypeAndFormatFromClass(typeClass));

			boolean required = available.getArgRequired(namespace, command, argumentName);
			parameter.setRequired(required);

			operation.addParametersItem(parameter);
		}
	}

	private void setPostParameters(String namespace, String command, AvailableCommands available, Operation operation) {
		CommandModel model = new CommandModel(namespace, command, available);

		RequestBody requestBody = new RequestBody()
			                                 .content(new Content()
																					 .addMediaType(jakarta.ws.rs.core.MediaType.APPLICATION_JSON, 
																						             new MediaType().schema(model)));
		operation.setRequestBody(requestBody);
	}

	CyNetwork emptyNetwork;
	CyNetworkView emptyView;

	// This is a wrapper around appMgr.getCurrentNetwork() to make sure
	// we *always* return a network. If getCurrentNetwork is null, we return
	// the emptyNetwork.
	private CyNetwork getNetwork() {
		if (applicationManager.getCurrentNetwork() != null)
			return applicationManager.getCurrentNetwork();

		if (emptyNetwork == null) {
			emptyNetwork = (networkFactory.createNetwork(SavePolicy.DO_NOT_SAVE));
			// Note: DO NOT CHANGE THE NETWORK NAME FROM
			// "cy:command_documentation_generation", it is necessary for a workaround.
			emptyNetwork.getRow(emptyNetwork).set(CyNetwork.NAME, "cy:command_documentation_generation");
		}
		return emptyNetwork;
	}

	private boolean setCurrentNetwork() {
		if (applicationManager.getCurrentNetwork() == null) {
			getNetwork();
			networkManager.addNetwork(emptyNetwork, true);
			return true;
		}
		return false;
	}

	private void resetCurrentNetwork(boolean reset) {
		if (!reset)
			return;
		applicationManager.setCurrentNetwork(null);
		networkManager.destroyNetwork(emptyNetwork);
		emptyNetwork = null;
	}

	private CyNetworkView getNetworkView() {
		if (applicationManager.getCurrentNetworkView() != null)
			return applicationManager.getCurrentNetworkView();

		if (emptyView == null) {
			cyEventHelper.silenceEventSource(networkViewManager);
			emptyView = (networkViewFactory.createNetworkView(getNetwork()));
		}
		return emptyView;
	}

	private boolean setCurrentNetworkView() {
		if (applicationManager.getCurrentNetworkView() == null) {
			getNetworkView();
			networkViewManager.addNetworkView(emptyView, true);
			return true;
		}
		return false;
	}

	public static boolean containsNull(JsonNode input) {
		if (input.isNull()) {
			return true;
		} else {
			for (JsonNode node : input) {
				if (containsNull(node)) {
					return true;
				}
			}
		}
		return false;
	}

	private void resetCurrentNetworkView(boolean reset) {
		if (!reset)
			return;
		applicationManager.setCurrentNetworkView(null);
		networkViewManager.destroyNetworkView(emptyView);
		cyEventHelper.unsilenceEventSource(networkViewManager);
		emptyView = null;
	}

	private final class CommandModel extends ArraySchema {

		public CommandModel(String namespace, String command, AvailableCommands available) {
			super();
			for (String argument : available.getArguments(namespace, command)) {

				Class<?> type = available.getArgType(namespace, command, argument);
				Schema schema = setParameterTypeAndFormatFromClass(type);
				schema.setName(argument);
				String description = available.getArgLongDescription(namespace, command, argument);
				if (description == null || description.length() == 0)
					description = available.getArgDescription(namespace, command, argument);

				String defaultString = available.getArgExampleStringValue(namespace, command, argument);
				if (defaultString != null && defaultString.length() > 0) {
					schema.setExample(defaultString);
				}

				try {
					// FIXME This calls a deprecated method because any other way of getting the
					// value of a tunable is
					// extremely complicated.
					Object value = available.getArgValue(namespace, command, argument);

					if (type.equals(ListSingleSelection.class) && value != null) {
						List<String> values = new ArrayList<String>();
						for (Object entry : ((ListSingleSelection) value).getPossibleValues()) {
							values.add(entry.toString());
						}
						/*
						 * if (values.contains(defaultString)) { Collections.swap(values, 0,
						 * values.indexOf(defaultString)); }
						 */
						schema.setEnum(values);
					} else if (type.equals(ListMultipleSelection.class) && value != null) {
						StringJoiner joiner = new StringJoiner(", ", " = [", "]");
						for (Object entry : ((ListMultipleSelection) value).getPossibleValues()) {
							joiner.add("'" + entry.toString() + "'");
						}
						description += joiner.toString();
					} else if (type.equals(CyTable.class)) {
						description += " [NodeTable -> Node:NetworkName , EdgeTable -> Edge:NetworkName , NetworkTable -> Network:NetworkName , "
								+ "UnassignedTable -> TableFileName]";
					}

				} catch (Exception e) {
					logger.error("Error handling command enum", e);
				}

				schema.setDescription(description);

				boolean required = available.getArgRequired(namespace, command, argument);

				this.addProperty(argument, schema);
				if (required) {
					this.addRequiredItem(argument);
				}
			}
		}

		@Override
		public String getDescription() {

			return "A list of command arguments";
		}

		@Override
		public String getTitle() {

			return "Command Arguments";
		}
	}

	@Produces(jakarta.ws.rs.core.MediaType.APPLICATION_JSON)
	@GET
	@Path("/")
	public String get() throws JsonProcessingException {
		updateSwagger();
		if (swaggerDefinition == null) {
			buildSwagger();
		}
		return swaggerDefinition;
	}

	@OpenAPIDefinition(info = @Info(description = SWAGGER_INFO_DESCRIPTION, version = "V2.0.0", title = "CyREST Command API"
	// termsOfService = "http://theweatherapi.io/terms.html",
	// contact = @Contact(
	// name = "Rain Moore",
	// email = "rain.moore@theweatherapi.io",
	// url = "http://theweatherapi.io"
	// ),
	// license = @License(
	// name = "Apache 2.0",
	// url = "http://www.apache.org/licenses/LICENSE-2.0"
	// )
	),
			// Be wary of this host parameter if you are using BeanConfig; use one or the
			// other, as they will
			// cause conflicts.
			// host = "localhost:1234",
			servers = { @Server(url = "http://localhost:1234") }, tags = { }, 
			            externalDocs = @ExternalDocumentation(description = "Cytoscape", url = "http://cytoscape.org/"))

	public static class CyRESTCommandSwaggerConfig implements ReaderListener {
		@Override
		public void beforeScan(OpenApiReader arg0, OpenAPI swagger) {

		}

		@Override
		public void afterScan(OpenApiReader reader, OpenAPI swagger) {

		}
	}

	/**
	 * Sets the Type and Format for the passed Parameter based on the passed
	 * Class produced by AvailableCommands
	 * 
	 * Note that this takes into account some basic primitives, plus String, but
	 * defaults to a String type for any other class. This was done because more
	 * complex arguments are generally translated from String using
	 * StringTunableHandler.
	 * 
	 * @see org.cytoscape.command.AvailableCommands
	 * @see org.cytoscape.command.StringTunableHandler
	 * 
	 * @param parameter
	 * @param clazz
	 */
	public static Schema setParameterTypeAndFormatFromClass(Class<?> clazz) {
		// FIXME This shouldn't be producing hard-coded strings here, but instead should
		// access some Swagger or JSON constant.
		// These were extracted from the Swagger Specification
		// (http://swagger.io/specification/)
		if (int.class.equals(clazz) || Integer.class.equals(clazz)) {
			return new IntegerSchema().type("integer").format("int32");
		} else if (long.class.equals(clazz) || Long.class.equals(clazz)) {
			return new IntegerSchema().type("integer").format("int32");
		} else if (float.class.equals(clazz) || Float.class.equals(clazz)) {
			return new NumberSchema().type("number").format("float");
		} else if (double.class.equals(clazz) || Double.class.equals(clazz)) {
			return new NumberSchema().type("number").format("double");
		} else if (String.class.equals(clazz)) {
			return new StringSchema().type("string");
		} else if (byte.class.equals(clazz) || Byte.class.equals(clazz)) {
			return new ByteArraySchema().type("byte");
		} else if (boolean.class.equals(clazz) || Boolean.class.equals(clazz)) {
			return new BooleanSchema().type("boolean");
		} else {
			return new StringSchema().type("string");
		}
	}
}
