package org.cytoscape.rest.internal.task;

import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import org.cytoscape.task.NetworkViewTaskFactory;

/**
 * Gives cyREST the "Show Graphics Details" task factory, which /v1/ui/lod uses.
 */
@Component(service = LevelOfDetails.class, immediate = true)
public class LevelOfDetails {
  
	private NetworkViewTaskFactory lod;
  
	@Activate
	public LevelOfDetails(@Reference(target = "(id=showGraphicsDetailsTaskFactory)") NetworkViewTaskFactory tf) {
		this.lod = tf;
	}
  
	public NetworkViewTaskFactory getLodTF() {
		return lod;
	}
  
}

