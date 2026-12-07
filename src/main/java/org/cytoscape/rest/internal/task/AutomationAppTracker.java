package org.cytoscape.rest.internal.task;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Feature;
import jakarta.ws.rs.ext.Provider;

import org.cytoscape.rest.internal.CyRESTConstants;
import org.cytoscape.service.util.CyServiceRegistrar;
import org.cytoscape.task.NetworkTaskFactory;
import org.cytoscape.task.NetworkViewCollectionTaskFactory;
import org.cytoscape.task.NetworkViewTaskFactory;
import org.cytoscape.task.TableTaskFactory;
import org.cytoscape.work.ServiceProperties;
import org.cytoscape.work.TaskFactory;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.BundleEvent;
import org.osgi.framework.BundleListener;
import org.osgi.framework.Filter;
import org.osgi.framework.ServiceReference;
import org.osgi.util.tracker.ServiceTracker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public class AutomationAppTracker extends ServiceTracker implements BundleListener
{
	private final static Logger logger = LoggerFactory.getLogger(AutomationAppTracker.class);
	
	Map<Bundle, Set<Object>> bundles;
	Map<String, Map<String, Bundle>> commandBundles;

	/** Called (outside any lock) whenever a JAX-RS resource/provider service is added or removed. */
	private volatile Runnable changeListener;

	public void setChangeListener(Runnable listener) {
		this.changeListener = listener;
	}

	private void fireChanged() {
		final Runnable l = changeListener;
		if (l != null) {
			try {
				l.run();
			} catch (Throwable t) {
				logger.error("Error notifying the REST whiteboard", t);
			}
		}
	}

	/** All currently tracked services that are JAX-RS resources, providers or features. */
	public List<Object> getJaxrsServices() {
		final List<Object> result = new ArrayList<Object>();
		synchronized (bundles) {
			for (Set<Object> services : bundles.values()) {
				for (Object service : services) {
					if (isJaxrsService(service))
						result.add(service);
				}
			}
		}
		return result;
	}

	private boolean isJaxrsService(Object service) {
		return service != null && (hasRegisterableAnnotation(service) || service instanceof Feature);
	}

	public AutomationAppTracker( BundleContext context, Filter filter) {
		super( context, filter, null );
		this.bundles = new HashMap<Bundle, Set<Object>>();
		this.commandBundles = new HashMap<String, Map<String, Bundle>>();
	}

	public Set<Bundle> getAppBundles() {
		synchronized (bundles) {
			return Collections.unmodifiableSet(new HashSet<Bundle>(bundles.keySet()));
		}
	}

	public Set<Object> getServices(Bundle bundle) {
		synchronized (bundles) {
			final Set<Object> services = bundles.get(bundle);
			return Collections.unmodifiableSet(services == null ? new HashSet<Object>() : new HashSet<Object>(services));
		}
	}
	
	private void delegateAddService( ServiceReference reference, Object service ) {
		if( isAutomationService(reference, service )) {
			addAutomationService(reference.getBundle(), service);
			fireChanged();
		}
		if (isCommand(reference, service)) {
			addAutomationService(reference.getBundle(), service);
			addCommand(reference);
		}
	}
	
	public String getMarkdownReport() {
		int runningAutomationBundles = 0;
		int totalAutomationBundles = 0;
		try {
			Set<Bundle> automationBundles = getAppBundles();
			totalAutomationBundles = automationBundles.size();
			for (Bundle bundle : automationBundles) {
				if (bundle.getState() == Bundle.ACTIVE) {
					runningAutomationBundles++;
				}
			}
		}
		catch (Throwable e) {
			logger.error("Error reporting running automation bundles.", e);
			return "_Error reporting running automation bundles. This document may not be complete._";
		}
		String summary;
		if (runningAutomationBundles == totalAutomationBundles) {
			summary = "";
		} else {
			summary = " Some API may not be listed. Try reloading this page. If this condition persists, check the Cytoscape error log for possible causes.";
		}
		return "_" + runningAutomationBundles + "/" + totalAutomationBundles  + " Automation Apps started." + summary + "_";
	}
	
	@Override
	public Object addingService( ServiceReference reference ) {
		if (reference == null) return null;
		Object service = super.addingService(reference);
		delegateAddService( reference, service );
		return service;
	}

	private void addAutomationService(Bundle bundle, Object service) {
		// System.out.println("addAutomationService: "+service);
		synchronized (bundles) {
			Set<Object> services = bundles.get(bundle);
			if (services == null) {
				services = new HashSet<Object>();
			}
			services.add(service);
			bundles.put(bundle, services);
		}
		initService(service);
	}

	private void initService(Object service) {
		// System.out.println("initService: "+service);
		/*
		try {
			Method method;
			if ((method = getMethod(service, "init", ResourceManager.class)) != null) {
				// System.out.println("Calling "+service+".init(ResourceManager)");
				method.invoke(service,manager);
				// System.out.println("done");
			} else if ((method = getMethod(service, "init", CyServiceRegistrar.class)) != null) {
				method.invoke(service,manager.getServiceRegistrar());
			}
		} catch (Exception iae) {
			logger.error("Unable to initialize: "+service);
		}
		*/
	}

	private Method getMethod(Object obj, String methodName, Class<?>... parameterTypes) {
		try {
			Method method = obj.getClass().getMethod(methodName, parameterTypes);
			return method;
		} catch (NoSuchMethodException e) {
			return null;
		}
	}

	private void addCommand(ServiceReference serviceReference) {
		
		String command = serviceReference.getProperty(ServiceProperties.COMMAND).toString();
		String commandNamespace = serviceReference.getProperty(ServiceProperties.COMMAND_NAMESPACE).toString();
		// System.out.println("addCommand: "+commandNamespace+" "+command);
		Map<String, Bundle> commandMap = commandBundles.get(commandNamespace);
		if (commandMap == null) {
			commandMap = new HashMap<String, Bundle>();
		}
		commandMap.put(command, serviceReference.getBundle());
		commandBundles.put(commandNamespace, commandMap);
	}
	
	@Override
	public void removedService( ServiceReference reference, Object service ) {
		boolean changed = false;
		synchronized (bundles) {
			Set<Object> bundleServices = bundles.get(reference.getBundle());
			if (bundleServices != null) {
				changed = bundleServices.remove(service) && isJaxrsService(service);
				if (bundleServices.size() > 0) {
					bundles.put(reference.getBundle(), bundleServices);
				} else {
					bundles.remove(reference.getBundle());
				}
			}
		}
		super.removedService(reference, service);
		if (changed)
			fireChanged();
	}

	@Override
	public void modifiedService( ServiceReference reference, Object service ) {
		super.modifiedService(reference, service);
	}

	private boolean isAutomationService( ServiceReference reference, Object service ) {
		return service != null && (hasRegisterableAnnotation( service ) || service instanceof Feature);
	}

	private boolean hasRegisterableAnnotation( Object service ) {
		boolean result = isRegisterableAnnotationPresent( service.getClass() );
		if( !result ) {
			Class<?>[] interfaces = service.getClass().getInterfaces();
			for( Class<?> type : interfaces ) {
				result = result || isRegisterableAnnotationPresent( type );
			}
		}
		return result;
	}

	public boolean isCommandTaskFactory(Object service) {
		if (service instanceof TaskFactory) {
			return true;
		}
		if (service instanceof NetworkTaskFactory) {
			return true;
		}
		if (service instanceof NetworkViewTaskFactory) {
			return true;
		}
		if (service instanceof NetworkViewCollectionTaskFactory) {
			return true;
		}
		if (service instanceof TableTaskFactory) {
			return true;
		}
		return false;
	}
	
	private boolean isCommand(ServiceReference reference, Object service) {
		if (service != null && isCommandTaskFactory(service)) {
			if (reference.getProperty(ServiceProperties.COMMAND) != null && reference.getProperty(ServiceProperties.COMMAND_NAMESPACE) != null) {
				return true;
			}
		}
		return false;
	}
	
	private boolean isRegisterableAnnotationPresent( Class<?> type ) 
	{
		return type.isAnnotationPresent( Path.class ) || type.isAnnotationPresent( Provider.class );
	}

	@Override
	public void bundleChanged(BundleEvent event) {
		if (event.getType() == BundleEvent.STOPPING  || event.getType() == BundleEvent.STOPPED || event.getType() == BundleEvent.UNINSTALLED) {
			final boolean had;
			synchronized (bundles) {
				had = bundles.remove(event.getBundle()) != null;
			}
			if (had)
				fireChanged();
		}
	}

	public String getCommandSourceApp(String commandNamespace, String command) {
		Map<String, Bundle> commandMap = commandBundles.get(commandNamespace);
		Bundle bundle = commandMap.get(command);
		Object bundleNameObject = bundle.getHeaders().get(CyRESTConstants.BUNDLE_NAME);
		String bundleName = null;
		if (bundleNameObject != null) {
			bundleName = bundleNameObject.toString();
		}
		return bundleName; 		
	}

}
