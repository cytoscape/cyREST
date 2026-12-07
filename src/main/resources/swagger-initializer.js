window.onload = function() {
  // The Cytoscape menu items pass the spec to load as ?url=...; default to the core CyREST spec.
  var params = new URLSearchParams(window.location.search);
  var specUrl = params.get("url") || (window.location.origin + "/v1/swagger.json");

  window.ui = SwaggerUIBundle({
    url: specUrl,
    dom_id: '#swagger-ui',
    deepLinking: true,
    presets: [
      SwaggerUIBundle.presets.apis,
      SwaggerUIStandalonePreset
    ],
    plugins: [
      SwaggerUIBundle.plugins.DownloadUrl
    ],
    layout: "StandaloneLayout"
  });
};
