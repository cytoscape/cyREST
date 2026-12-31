package org.cytoscape.rest.internal;

import java.io.File;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.Dictionary;
import java.util.HashMap;
import java.util.Hashtable;
import java.util.Map;
import java.util.Properties;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.osgi.framework.Bundle;
import org.osgi.framework.ServiceReference;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;


import org.cytoscape.ci.CIErrorFactory;
import org.cytoscape.ci.CIExceptionFactory;
import org.cytoscape.ci.CIResponseFactory;
import org.cytoscape.util.json.CyJSONUtil;
import org.cytoscape.app.event.AppsFinishedStartingEvent;
import org.cytoscape.app.event.AppsFinishedStartingListener;
import org.cytoscape.application.swing.CyAction;
import org.cytoscape.io.BasicCyFileFilter;
import org.cytoscape.io.DataCategory;
import org.cytoscape.io.read.InputStreamTaskFactory;
import org.cytoscape.io.util.StreamUtil;
import org.cytoscape.io.write.CyNetworkViewWriterFactory;
import org.cytoscape.model.CyNetworkFactory;
import org.cytoscape.model.CyNetworkManager;
import org.cytoscape.model.subnetwork.CyRootNetworkManager;
import org.cytoscape.view.model.CyNetworkViewFactory;
import org.cytoscape.property.CyProperty;
import org.cytoscape.service.util.AbstractCyActivator;
import org.cytoscape.service.util.CyServiceRegistrar;
import org.cytoscape.task.NetworkViewTaskFactory;

import org.cytoscape.rest.internal.reader.EdgeListReaderFactory;
import org.cytoscape.rest.internal.resource.AlgorithmicResource;
import org.cytoscape.rest.internal.resource.AppsResource;
import org.cytoscape.rest.internal.resource.CollectionResource;
import org.cytoscape.rest.internal.resource.MiscResource;
import org.cytoscape.rest.internal.resource.NetworkNameResource;
import org.cytoscape.rest.internal.resource.SessionResource;
import org.cytoscape.rest.internal.task.AllAppsStartedListener;
import org.cytoscape.rest.internal.task.AutomationAppTracker;
import org.cytoscape.rest.internal.task.ResourceManager;


import org.osgi.framework.BundleContext;
import org.osgi.util.tracker.ServiceTracker;

import org.slf4j.Logger;
import org.cytoscape.rest.internal.jaxrs.JaxrsWhiteboard;
import org.slf4j.LoggerFactory;


public class CyActivator extends AbstractCyActivator
{

	private CyServiceRegistrar registrar;
	private static final Logger logger = LoggerFactory.getLogger(CyActivator.class);

	private String port = ResourceManager.DEF_PORT_NUMBER.toString();
	private	AutomationAppTracker automationAppTracker = null;
	private JaxrsWhiteboard whiteboard = null;
	private ServiceTracker cytoscapeJsWriterFactory = null;
	private ServiceTracker cytoscapeJsReaderFactory = null;

	@Reference
	private	ResourceManager resourceManager = null;

  public CyActivator() {
    super();
  }

	@Override
	public void start(BundleContext bc) {
		registrar = getService(bc, CyServiceRegistrar.class);

		final StreamUtil streamUtil = getService(bc, StreamUtil.class);
		final CyNetworkFactory netFact = getService(bc, CyNetworkFactory.class);
		final CyNetworkViewFactory netViewFact = getService(bc, CyNetworkViewFactory.class);
    final CyNetworkManager netMan = getService(bc, CyNetworkManager.class);
		final CyRootNetworkManager cyRootNetworkManager = getService(bc, CyRootNetworkManager.class);
		final BundleResourceProvider resourceProvider = new BundleResourceProvider(bc);

		port = resolvePort(bc);


		// We need to do these here because the CyServiceRegistrar doesn't provide the createFilter
		// method.
		try {
			automationAppTracker = new AutomationAppTracker(bc, bc.createFilter(CyRESTConstants.ANY_SERVICE_FILTER));
			automationAppTracker.open();
			bc.addBundleListener(automationAppTracker);

			cytoscapeJsWriterFactory = new ServiceTracker(bc, bc.createFilter("(&(objectClass=org.cytoscape.io.write.CyNetworkViewWriterFactory)(id=cytoscapejsNetworkWriterFactory))"), null);
			cytoscapeJsWriterFactory.open();
			cytoscapeJsReaderFactory = new ServiceTracker(bc, bc.createFilter("(&(objectClass=org.cytoscape.io.read.InputStreamTaskFactory)(id=cytoscapejsNetworkReaderFactory))"), null);
			cytoscapeJsReaderFactory.open();

			// The trackers have to exist before the ResourceManager is given them
			resourceManager = new ResourceManager(registrar, resourceProvider, bc,
			 																			cytoscapeJsReaderFactory, cytoscapeJsWriterFactory, port);
			resourceManager.setAutomationAppTracker(automationAppTracker);
			// Without this, GET /v1/ never reports allAppsStarted: true
			registerService(bc, resourceManager.getAllAppsStartedListener(), AppsFinishedStartingListener.class, new Properties());
			registerService(bc, resourceManager, ResourceManager.class, new Properties());

		} catch (Exception e) {
			logger.error("Unable to initialize service trackers", e);
			e.printStackTrace();
		}

		try {
			setPortConfig(bc);
		} catch (Exception e) {
			logger.error("Unable to set the default port", e);
		}

		CyRESTCoreSwaggerAction swaggerCoreAction = new CyRESTCoreSwaggerAction(resourceManager);
    registerService(bc, swaggerCoreAction, CyAction.class, new Properties());

    CyRESTCommandSwaggerAction swaggerCommandAction = new CyRESTCommandSwaggerAction(resourceManager);
    registerService(bc, swaggerCommandAction, CyAction.class, new Properties());

    CyAutomationAction automationAction = new CyAutomationAction(registrar);
    registerService(bc, automationAction, CyAction.class, new Properties());



		// CI (Cytoscape Interface) services. Apps that publish REST resources look these up in the service registry
		// (CIServiceManager-style ServiceTrackers), as does CommandResource; cyREST registered them, so we must too.
		registerService(bc, new CIResponseFactoryImpl(), CIResponseFactory.class, new Properties());
		registerService(bc, new CIExceptionFactoryImpl(), CIExceptionFactory.class, new Properties());
		registerService(bc, new CIErrorFactoryImpl(getLogLocation(bc)), CIErrorFactory.class, new Properties());
		// CyJSONUtil is a Cytoscape API service (util-api) that cyREST implemented; apps use it to serialize model objects.
		registerService(bc, new CyJSONUtilImpl(), CyJSONUtil.class, new Properties());

		// Extra readers and writers
    final BasicCyFileFilter elFilter = new BasicCyFileFilter(new String[] { "el" },
        new String[] { "text/edgelist" }, "Edgelist files", DataCategory.NETWORK, streamUtil);
    final EdgeListReaderFactory edgeListReaderFactory = new EdgeListReaderFactory(elFilter, netViewFact, netFact,
        netMan, cyRootNetworkManager);
    final Properties edgeListReaderFactoryProps = new Properties();
    edgeListReaderFactoryProps.setProperty("ID", "edgeListReaderFactory");
    registerService(bc, edgeListReaderFactory, InputStreamTaskFactory.class, edgeListReaderFactoryProps);
    // NetworkResource looks the factory up by its concrete class
    registerService(bc, edgeListReaderFactory, EdgeListReaderFactory.class, new Properties());

		// Publish the Jersey (Jakarta REST) application. Resources are SCR components that appear as OSGi services
		// at their own pace; the whiteboard follows them and reloads the application as they come and go.
		try {
			whiteboard = new JaxrsWhiteboard(bc, automationAppTracker);
			whiteboard.start();
		} catch (Exception e) {
			logger.error("Unable to start CyREST", e);
		}
	}

	public class KickJaxb implements Runnable {
		@Override
		public void run() {
			try {
				Thread.sleep(5000);
				initiateCall();
			} catch (Exception e) {
				logger.debug("Initial REST call failed: {}", e.getMessage());
			}
		}
	}

	@Override
	public void shutDown() {
		if (whiteboard != null) {
			whiteboard.stop();
			whiteboard = null;
		}
		if (cytoscapeJsWriterFactory != null) {
      cytoscapeJsWriterFactory.close();
    }
    if (cytoscapeJsReaderFactory != null) {
      cytoscapeJsReaderFactory.close();
    }
    super.shutDown();
	}

	/**
	 * For some reason, we need to "kick" the jaxb wiring to get the
	 * first call to work.  This does that.  It will generate a backtrace,
	 * but that's somewhat intentional.
	 */
	public void initiateCall() throws Exception {
		URL url = new URI("http://"+ResourceManager.HOST+":"+port+"/v1/version").toURL();
		logger.debug("Calling {}", url);
		HttpURLConnection con = (HttpURLConnection) url.openConnection();
		con.setRequestMethod("GET");
		int status = con.getResponseCode();
	}

  /**
   * Set the port the CyREST service will be listening on.
   *
   * @param context
   * @throws Exception
   */
	// TODO: get the port from the command line, if provided
	/**
	 * Location of Cytoscape's log file (from the org.cytoscape configuration), used by CIErrorFactory to point
	 * clients at the log. Returns an empty URI if it can't be determined.
	 */
	private URI getLogLocation(BundleContext bc) {
		String logLocation = null;
		try {
			ConfigurationAdmin configurationAdmin = getService(bc, ConfigurationAdmin.class);
			if (configurationAdmin != null) {
				Configuration config = configurationAdmin.getConfiguration("org.cytoscape", null);
				Dictionary<?, ?> dictionary = config == null ? null : config.getProperties();
				Object logObject = dictionary == null ? null : dictionary.get("org.cytoscape.logging.file");
				if (logObject instanceof String)
					logLocation = (String) logObject;
			}
		} catch (Exception e) {
			logger.warn("CyREST is unable to find the Cytoscape log", e);
		}
		if (logLocation != null)
			return new File(logLocation).toURI();
		try {
			return new URI("");
		} catch (URISyntaxException e) {
			return null;
		}
	}

	/**
	 * The REST port: the -R command line option if given, else rest.port in cytoscape3.props,
	 * else the default (1234), which is then saved to cytoscape3.props.
	 */
	@SuppressWarnings("unchecked")
	private String resolvePort(BundleContext bc) {
		final String defaultPort = ResourceManager.DEF_PORT_NUMBER.toString();
		try {
			final CyProperty<Properties> commandLineProps =
					getService(bc, CyProperty.class, "(cyPropertyName=commandline.props)");
			final String argumentPort = commandLineProps.getProperties().getProperty(ResourceManager.PORT_NUMBER_PROP);
			if (isValidPort(argumentPort))
				return argumentPort.trim();
		} catch (Exception e) {
			logger.warn("Unable to read the command line properties", e);
		}
		try {
			final Properties props =
					((CyProperty<Properties>) getService(bc, CyProperty.class, "(cyPropertyName=cytoscape3.props)")).getProperties();
			final String savedPort = props.getProperty(ResourceManager.PORT_NUMBER_PROP);
			if (isValidPort(savedPort))
				return savedPort.trim();
			if (savedPort != null)
				logger.warn("Ignoring invalid {} value '{}'; using {}", ResourceManager.PORT_NUMBER_PROP, savedPort, defaultPort);
			else
				props.setProperty(ResourceManager.PORT_NUMBER_PROP, defaultPort);
		} catch (Exception e) {
			logger.warn("Unable to read cytoscape3.props", e);
		}
		return defaultPort;
	}

	private static boolean isValidPort(String value) {
		if (value == null)
			return false;
		try {
			final int p = Integer.parseInt(value.trim());
			return p > 0 && p <= 65535;
		} catch (NumberFormatException e) {
			return false;
		}
	}

	@SuppressWarnings({"rawtypes", "unchecked"})
  private void setPortConfig(BundleContext context) throws Exception
  {
    ServiceReference configurationAdminReference =
        context.getServiceReference(ConfigurationAdmin.class.getName());

    if (configurationAdminReference != null)
    {
      ConfigurationAdmin configurationAdmin = (ConfigurationAdmin) context.getService(configurationAdminReference);

      Configuration config = configurationAdmin.getConfiguration("org.ops4j.pax.web", null);

      Dictionary<String, Object> dictionary = new Hashtable<String, Object>();
      dictionary.put("org.osgi.service.http.port", port);
      //Set session timeout to infinite (while Cytoscape is running)
      dictionary.put("org.ops4j.pax.web.session.timeout", "0");

      config.update(dictionary);

      context.ungetService(configurationAdminReference);
			resourceManager.setCyRESTPort(port);
    }
    else
    {
      throw new IllegalStateException("No available ConfigurationAdmin service.");
    }
  }

}
