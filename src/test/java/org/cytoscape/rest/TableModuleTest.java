package org.cytoscape.rest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collection;


import org.cytoscape.model.CyNetwork;
import org.cytoscape.model.CyTable;
import org.cytoscape.model.NetworkTestSupport;
import org.cytoscape.rest.internal.serializer.TableModule;
import org.junit.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

public class TableModuleTest {

	private ObjectMapper tableObjectMapper;
	private final NetworkTestSupport testSupport = new NetworkTestSupport();

	@Test
	public void testTableSerializer() throws Exception {
		this.tableObjectMapper = new ObjectMapper();
		this.tableObjectMapper.registerModule(new TableModule());
		
		final CyNetwork network = buildNetwork();
		final Collection<CyTable> tables = new ArrayList<CyTable>();
		tables.add(network.getDefaultNetworkTable());
		
		final String serializedTable = tableObjectMapper.writeValueAsString(tables);
		assertNotNull(serializedTable);
		
		assertTrue(serializedTable.contains("\"description\""));
		
		checkParsedTable(serializedTable);
		
	}
	
	private final CyNetwork buildNetwork() {
		
		final CyNetwork network = testSupport.getNetwork();
		network.getRow(network).set(CyNetwork.NAME, "network1");
		network.getDefaultNetworkTable().createColumn("description", String.class, false);
		network.getRow(network).set("description", "this is a test");
		
		// final CyNode node1 = network.addNode();
		// final CyNode node2 = network.addNode();
		// final CyNode node3 = network.addNode();
		// final CyEdge edge = network.addEdge(node1, node2, true);
		
		return network;
	}


	/**
	 * Parse the serialized tables back and check their structure: one table, with rows, keyed by SUID.
	 * (This used to be checked in JavaScript through javax.script; Java 15+ ships no JavaScript engine.)
	 */
	private void checkParsedTable(final String result) throws Exception {
		final JsonNode tables = new ObjectMapper().readTree(result);
		assertTrue("expected a JSON array of tables", tables.isArray());
		assertEquals(1, tables.size());

		final JsonNode table = tables.get(0);
		assertTrue("table has no rows", table.hasNonNull("rows"));
		assertEquals("SUID", table.path("primaryKey").asText());
	}
}