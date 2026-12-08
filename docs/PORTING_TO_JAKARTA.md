# Porting a Cytoscape REST App to Jakarta REST (Cytoscape 3.11)

Last updated December 7, 2026.

## Overview

An app that publishes CyREST endpoints with `javax.ws.rs` must be rebuilt against Jakarta REST (`jakarta.ws.rs`) and OpenAPI 3 annotations to work in Cytoscape 3.11. Unported apps fail at startup with `NoClassDefFoundError: javax/ws/rs/WebApplicationException`, and their endpoints are never served.

Cytoscape 3.11 runs on Karaf 4.5.0 and Java 25. Karaf 4.5's web server (Pax Web 11) supports only Jakarta Servlet, so the old javax stack (cyREST 3.x on the Aries JAX-RS whiteboard and CXF) cannot run. REST is now served by **CyREST 4.0.0**: a Jersey 3.1 servlet on port 1234 that publishes every JAX-RS resource apps register as OSGi services. Its Swagger page uses the OpenAPI 3 reader, so Swagger 1.x annotations (`io.swagger.annotations`) are ignored.

What stays the same: you still register a resource object as an OSGi service in your `CyActivator`, and you still use the CI API (`CIResponseFactory`, `CIExceptionFactory`, `CIErrorFactory`) and `CyJSONUtil` from the service registry. URLs, JSON payloads and command namespaces do not change.

The port has six steps:

1. Update `pom.xml`: Jakarta REST API, OpenAPI 3 annotations, Cytoscape API 3.11, bundle plugin 6.0.0.
2. Rename `javax.ws.rs` to `jakarta.ws.rs` in your sources and tests.
3. Convert Swagger 1.x annotations to OpenAPI 3.
4. Check that each resource is registered so CyREST finds it, and tagged so Swagger lists it.
5. Rebuild against the Jakarta CI API.
6. Build, check the bundle manifest, and test the endpoints and Swagger page.

## Before you start

You need the Cytoscape 3.11 API (`3.11.0-SNAPSHOT` until release) installed in your local Maven repository, and a Cytoscape 3.11 build with CyREST 4.0.0 or later, which registers the CI services and exports the OpenAPI 3 annotation packages (see Step 4 and Step 5).

Work on a branch cut from the commit that produced your currently released version (for example its release tag), not from an old development branch. Bump the minor version, so users and the App Store can tell the Jakarta build from the javax one.

To see how much work your app needs, run these from its root:

```bash
# JAX-RS and other Java EE packages that moved to jakarta.*
grep -rn --include=*.java -E 'javax\.(ws\.rs|xml\.bind|validation|inject|servlet)' src
# Swagger 1.x annotations, and which attributes you use
grep -rhn --include=*.java -o -E '@Api[A-Za-z]*' src | sort | uniq -c
# CI API and CyJSONUtil use
grep -rln --include=*.java -E 'org\.cytoscape\.ci|CyJSONUtil' src
# Dependencies that need replacing
grep -n -E 'javax\.ws\.rs|swagger-annotations|jersey|<cytoscape.api.version>|maven-bundle-plugin' pom.xml
```

Leave `javax.swing`, `javax.imageio` and other packages that are part of the JDK alone: only the Java EE packages moved to `jakarta.*`.

## Step 1: Update pom.xml

Replace the javax JAX-RS and Swagger 1.x dependencies, move to the 3.11 API, and update the bundle plugin. Keep both new dependencies at `provided` scope.

| Change | Before (typical) | After |
| --- | --- | --- |
| JAX-RS API | `javax.ws.rs:javax.ws.rs-api:2.0` or `2.1` | `jakarta.ws.rs:jakarta.ws.rs-api:3.1.0` |
| Swagger annotations | `io.swagger:swagger-annotations:1.5.x` | `io.swagger.core.v3:swagger-annotations-jakarta:2.2.39` |
| Cytoscape API | `<cytoscape.api.version>3.8.0</cytoscape.api.version>` | `3.11.0-SNAPSHOT` |
| Bundle plugin | `<maven-bundle-plugin.version>4.1.0</maven-bundle-plugin.version>` | `6.0.0` |
| Jersey test dependencies | `org.glassfish.jersey.*:2.x` | `3.1.10` |
| Project version | `1.3.1` | next minor, for example `1.4.0` |

```xml
<dependency>
    <groupId>jakarta.ws.rs</groupId>
    <artifactId>jakarta.ws.rs-api</artifactId>
    <version>3.1.0</version>
    <scope>provided</scope>
</dependency>
<dependency>
    <groupId>io.swagger.core.v3</groupId>
    <artifactId>swagger-annotations-jakarta</artifactId>
    <version>2.2.39</version>
    <scope>provided</scope>
</dependency>
```

Never embed either of these in your bundle. Your resources must load the same `jakarta.ws.rs` classes as Jersey, and the same OpenAPI annotation classes as CyREST's Swagger builder. A private copy compiles fine but makes your endpoints invisible: CyREST checks for *its* `@Path` and `@Tag` classes, not yours. An `Embed-Dependency` of `*;scope=!provided|test` (the usual setting in Cytoscape apps) already leaves `provided` dependencies out.

Watch for a library that brings the annotations in transitively. With `Embed-Transitive` set to `true`, a compile dependency such as `ndex-object-model` (which depends on `io.swagger.core.v3:swagger-annotations`) puts a private copy into your bundle. Exclude it from that dependency:

```xml
<dependency>
    <groupId>org.ndexbio.client</groupId>
    <artifactId>ndex-java-client</artifactId>
    <version>2.5.2</version>
    <exclusions>
        <exclusion>
            <groupId>io.swagger.core.v3</groupId>
            <artifactId>swagger-annotations</artifactId>
        </exclusion>
    </exclusions>
</dependency>
```

Check with `mvn dependency:tree -Dincludes=io.swagger.core.v3,jakarta.ws.rs,javax.ws.rs`: only `provided` entries should appear.

Declare every Cytoscape API dependency, `ci-api` included, as `provided`, and declare `org.osgi:osgi.core` yourself (also `provided`) if your code uses OSGi classes. Before 3.11, `ci-api` and `app-api` depended on `osgi.core` at compile scope. A compile-scope `ci-api` therefore pulled `osgi.core` in transitively, and `Embed-Transitive` embedded it, because the usual `groupId=!org.cytoscape` filter doesn't exclude `org.osgi`. The app then failed to start with `LinkageError: loader constraint violation ... org.osgi.framework.BundleContext`. The 3.11 API poms declare it `provided`, so it no longer reaches your compile classpath through them. If `Bundle-ClassPath` in your manifest lists any `osgi.*` jar, look for a dependency like this.

Your `Import-Package` decides what happens when REST is missing. The common `*;resolution:=optional` lets the app install anyway and fail later, when the first REST class loads. To fail at install time instead, import JAX-RS mandatorily:

```xml
<Import-Package>jakarta.ws.rs*,*;resolution:=optional</Import-Package>
```

If you compile with `<release>25</release>`, the bnd 7.0 inside maven-bundle-plugin 6.0.0 does not recognize the class files and writes `Require-Capability: osgi.ee=UNKNOWN`, so the bundle never resolves. Add bnd 7.2.0 to the plugin (Cytoscape's own modules get this from their parent pom). Apps compiled for Java 11 or 17 don't need it.

```xml
<plugin>
    <groupId>org.apache.felix</groupId>
    <artifactId>maven-bundle-plugin</artifactId>
    <version>6.0.0</version>
    <dependencies>
        <dependency>
            <groupId>biz.aQute.bnd</groupId>
            <artifactId>biz.aQute.bndlib</artifactId>
            <version>7.2.0</version>
        </dependency>
    </dependencies>
    ...
</plugin>
```

## Step 2: Rename javax.ws.rs to jakarta.ws.rs

Jakarta REST 3.1 is JAX-RS 2.1 under a new root package: every class and annotation keeps its name, so the rename is mechanical. Do it in tests too, and in fully qualified uses such as `@Produces(javax.ws.rs.core.MediaType.APPLICATION_JSON)`, not just in imports.

```bash
grep -rl --include=*.java 'javax\.ws\.rs' src | xargs sed -i 's/javax\.ws\.rs/jakarta.ws.rs/g'
```

Rename these the same way if your app uses them:

| javax package | Jakarta package | Jakarta API dependency |
| --- | --- | --- |
| `javax.ws.rs` | `jakarta.ws.rs` | `jakarta.ws.rs:jakarta.ws.rs-api:3.1.0` |
| `javax.validation` | `jakarta.validation` | `jakarta.validation:jakarta.validation-api:3.0.2` |
| `javax.inject` | `jakarta.inject` | `jakarta.inject:jakarta.inject-api:2.0.1` |
| `javax.xml.bind` | `jakarta.xml.bind` | `jakarta.xml.bind:jakarta.xml.bind-api:4.0.2` |
| `javax.annotation.PostConstruct` and friends | `jakarta.annotation` | `jakarta.annotation:jakarta.annotation-api:2.1.1` |

Cytoscape 3.11 supplies all of these at runtime, so declare them `provided`. If your app embeds a library that itself uses `javax.ws.rs` (an old Jersey client, for example), move to its Jakarta release too, because the javax API is no longer available.

## Step 3: Convert Swagger 1.x annotations to OpenAPI 3

The CyREST API page is built by the OpenAPI 3 reader from swagger-core 2.2, which ignores `io.swagger.annotations`. Replace every Swagger 1.x annotation with its OpenAPI 3 counterpart from `io.swagger.v3.oas.annotations`. The script in [`tools/swagger3.py`](tools/swagger3.py) converts the common cases (see the appendix).

| Swagger 1.x | OpenAPI 3 | Notes |
| --- | --- | --- |
| `@Api(tags = {"Apps: X"})` | `@Tag(name = "Apps: X")` | Required for Swagger to list the class (Step 4). One `@Tag` per tag. |
| `@ApiOperation(value = S, notes = N, response = R.class)` | `@Operation(summary = S, description = N, responses = { @ApiResponse(responseCode = "200", description = "Success", content = @Content(schema = @Schema(implementation = R.class))) })` | Leave out `content` when `R` is the JAX-RS `Response`, which says nothing about the payload. |
| `@ApiResponses({ ... })` | `@ApiResponses(value = { ... })` | Same name, new package. |
| `@ApiResponse(code = 404, message = M, response = R.class)` | `@ApiResponse(responseCode = "404", description = M, content = @Content(schema = @Schema(implementation = R.class)))` | `responseCode` is a string. |
| `@ApiParam(value = D, required = true)` on a `@PathParam` or `@QueryParam` | `@Parameter(description = D, required = true)` | `defaultValue = V` becomes `schema = @Schema(defaultValue = V)`. |
| `@ApiParam(value = D)` on the request body | `@RequestBody(description = D)` | From `io.swagger.v3.oas.annotations.parameters`, not Spring's. |
| `@ApiParam(hidden = true)` | `@Parameter(hidden = true)` | |
| `@ApiImplicitParams(@ApiImplicitParam(paramType = "body", ...))` | `@RequestBody(...)` on the real body parameter | No direct equivalent: document the parameter itself. |
| `@ApiModel(value = T, description = D, parent = P.class)` | `@Schema(title = T, description = D)` | Use `title`, not `name`: `name` renames the schema, and two models with the same display name would merge. Drop `parent`; inherited fields are documented anyway. |
| `@ApiModelProperty(value = D, required = true, example = E)` | `@Schema(description = D, requiredMode = Schema.RequiredMode.REQUIRED, example = E)` | `allowableValues = "a,b"` becomes `allowableValues = { "a", "b" }`. Fold `notes` into `description`. |

This is copycat-layout's endpoint before and after the port:

```java
// Before: javax.ws.rs + Swagger 1.x
@Api(tags = { "Layouts" })
@Path("/v1/apply/layouts/copycat")
public class CopycatLayoutResource {
    @PUT
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    @Path("/{sourceViewSUID}/{targetViewSUID}")
    @ApiOperation(value = "Copy network view layout to another view", notes = GENERIC_SWAGGER_NOTES,
            response = CopycatLayoutResponse.class)
    @ApiResponses(value = {
            @ApiResponse(code = 404, message = "Network View does not exist", response = CIResponse.class) })
    public Response copyCurrentLayout(
            @PathParam("sourceViewSUID") @ApiParam(value = "Source network view SUID (or \"current\")") String sourceViewSUID,
            @PathParam("targetViewSUID") @ApiParam(value = "Target network view SUID (or \"current\")") String targetViewSUID,
            @ApiParam(value = "Clone the specified network view layout onto another network view") CopycatWithViewSUIDsLayoutParameters params) {
```

```java
// After: jakarta.ws.rs + OpenAPI 3
@Tag(name = "Layouts")
@Path("/v1/apply/layouts/copycat")
public class CopycatLayoutResource {
    @PUT
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    @Path("/{sourceViewSUID}/{targetViewSUID}")
    @Operation(summary = "Copy network view layout to another view", description = GENERIC_SWAGGER_NOTES,
            responses = { @ApiResponse(responseCode = "200", description = "Success",
                    content = @Content(schema = @Schema(implementation = CopycatLayoutResponse.class))) })
    @ApiResponses(value = {
            @ApiResponse(responseCode = "404", description = "Network View does not exist",
                    content = @Content(schema = @Schema(implementation = CIResponse.class))) })
    public Response copyCurrentLayout(
            @PathParam("sourceViewSUID") @Parameter(description = "Source network view SUID (or \"current\")") String sourceViewSUID,
            @PathParam("targetViewSUID") @Parameter(description = "Target network view SUID (or \"current\")") String targetViewSUID,
            @RequestBody(description = "Clone the specified network view layout onto another network view") CopycatWithViewSUIDsLayoutParameters params) {
```

The imports this needs:

```java
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
```

Put the success response inside `@Operation(responses = ...)` rather than as a separate method-level `@ApiResponse` next to `@ApiResponses`. Java does not allow a repeatable annotation and its container on the same method when the annotation appears more than once.

## Step 4: Register resources so they are served and documented

Registration is unchanged: register an instance of your resource as an OSGi service, under any interface or class name. CyREST watches every service in the framework and decides from the object's annotations whether it is a REST resource.

```java
// in CyActivator.start(BundleContext bc)
CopycatLayoutResource resource = new CopycatLayoutResource(...);
registerService(bc, resource, CopycatLayoutResource.class, new Properties());
```

These are the rules CyREST applies:

1. **Served by Jersey** when the service object's class, or an interface the class implements directly, carries `jakarta.ws.rs.Path` (a resource) or `jakarta.ws.rs.ext.Provider` (a filter, exception mapper or message body reader/writer). An object implementing `jakarta.ws.rs.core.Feature` is also accepted. A `javax.ws.rs.Path` is silently ignored.
2. **Listed on the CyREST API page** (`/v1/swagger.json`) only when that same class or interface carries both `@Path` and OpenAPI's `@Tag`. A served endpoint with no `@Tag` works but stays undocumented.
3. **Opted out** when the service has the property `com.eclipsesource.jaxrs.publish=false`.
4. **One instance**: Jersey receives the object you registered and uses it for every request, so the resource must be thread-safe. Scope annotations such as `@ApplicationScoped`, `@RequestScoped` or `@Singleton` have no effect.
5. **Live updates**: when your bundle starts, stops or re-registers a resource, CyREST reloads the Jersey application, and the Swagger document is rebuilt on its next request.

Both layouts used by existing apps work:

| Layout | Where the annotations go | Register under | Examples |
| --- | --- | --- | --- |
| Annotated class | `@Tag`, `@Path` and the method annotations on the class | The class | copycat-layout, diffusion |
| Annotated interface | `@Tag`, `@Path` and the method annotations on an interface; the class implements it directly | The interface | cy-ndex-2, aMatReader |

The interface must be implemented directly by the registered object's class, not by a superclass. Annotations inherited through a superclass are not checked.

Use a tag of the form `Apps: <App Name>` (for example `Apps: CyNDEx-2`), so your endpoints are grouped under your app on the Swagger page. Using a core tag such as `Layouts` places them with the core endpoints instead.

Commands need nothing extra. A task factory registered with the `COMMAND` and `COMMAND_NAMESPACE` properties appears on the separate CyREST Command API page (Help → Automation → CyREST Command API) and is callable at `/v1/commands/<namespace>/<command>`.

## Step 5: Rebuild against the Jakarta CI API

The CI API (`org.cytoscape.ci`, in `ci-api`) moved to Jakarta in 3.11: `CIExceptionFactory.getCIException(...)` now returns `jakarta.ws.rs.WebApplicationException`. A bundle compiled against an older `ci-api` fails with `NoSuchMethodError` the first time it reports an error, so recompiling with `cytoscape.api.version` 3.11 (Step 1) is required even if your code doesn't change.

CyREST 4.0.0 registers the same services cyREST 3.x did. Look them up as before, ideally through a `ServiceTracker`, because CyREST may start after your app:

| Service | Used for |
| --- | --- |
| `org.cytoscape.ci.CIResponseFactory` | Wrapping results in the standard `{data, errors}` CI response |
| `org.cytoscape.ci.CIExceptionFactory` | Building the `WebApplicationException` to throw for an error response |
| `org.cytoscape.ci.CIErrorFactory` | Building `CIError` entries, with a link to the Cytoscape log |
| `org.cytoscape.util.json.CyJSONUtil` | Serializing networks, nodes, edges, rows and columns to CyREST JSON |

```java
ServiceTracker ciExceptionFactoryTracker = new ServiceTracker(bc,
        bc.createFilter("(objectClass=org.cytoscape.ci.CIExceptionFactory)"), null);
ciExceptionFactoryTracker.open();
...
CIExceptionFactory ciExceptionFactory = (CIExceptionFactory) ciExceptionFactoryTracker.getService();
throw ciExceptionFactory.getCIException(404, new CIError[] { error });
```

The services are available only while CyREST is running. `getService()` returns `null` before it starts, so look the factory up when a request arrives, not once in your constructor.

## Step 6: Build, check the manifest, and test

Build with `mvn install`. Then check the generated manifest before installing the app: most porting mistakes show up there.

```bash
unzip -p target/<your-app>-<version>.jar META-INF/MANIFEST.MF | tr -d '\r' \
  | sed -e ':a;N;$!ba;s/\n //g' | grep -E '^(Import-Package|Require-Capability)' | tr ',' '\n' \
  | grep -E 'ws\.rs|swagger|osgi\.ee'
```

| Look for | Good | Bad, and what it means |
| --- | --- | --- |
| JAX-RS import | `jakarta.ws.rs;version="[3.1,4)"` | `javax.ws.rs`: a javax reference is left in your code or an embedded library |
| OpenAPI import | `io.swagger.v3.oas.annotations...;version="[2.2,3)"` | No import: the annotations were embedded, so Swagger won't see them |
| Swagger 1.x | (absent) | `io.swagger.annotations`: unconverted annotations |
| Java requirement | `osgi.ee=JavaSE` with a version | `osgi.ee=UNKNOWN`: bnd is too old for your class files (Step 1) |

Then install the app in Cytoscape 3.11 (through the App Manager, or by adding it to the distribution for a core app) and test it:

```bash
# the endpoint answers
curl -s http://localhost:1234/v1/<your path>
# your tag is in the CyREST API document
curl -s http://localhost:1234/v1/swagger.json | grep -c 'Apps: <App Name>'
```

Finally, open Help → Automation → CyREST API and check your section: each operation, its parameters and its response models should appear. Trigger one error case too (an unknown SUID, say), to confirm the CI error response comes back intact.

## Troubleshooting

| Symptom | Cause | Fix |
| --- | --- | --- |
| App fails to start: `NoClassDefFoundError: javax/ws/rs/WebApplicationException` | The app still uses `javax.ws.rs`; nothing in 3.11 provides it | Steps 1 and 2 |
| Karaf boot fails: `missing requirement ... osgi.wiring.package=javax.ws.rs` | A bundle imports `javax.ws.rs` mandatorily | Steps 1 and 2 for that bundle |
| Bundle won't resolve: `missing requirement ... osgi.ee=UNKNOWN` | bnd too old for the class-file version | bnd 7.2.0 in the bundle plugin (Step 1) |
| App fails to start: `LinkageError: loader constraint violation ... BundleContext` | OSGi API classes embedded in the bundle (a compile-scope Cytoscape API dependency) | Declare it `provided` (Step 1) |
| Endpoint returns 404 | `@Path` is javax, sits on a superclass or an indirect interface, or the resource was never registered | Steps 2 and 4; check your bundle is Active (`bundle:list` in the Karaf console) |
| Endpoint works but isn't on the CyREST API page | No `@Tag` beside `@Path`; Swagger 1.x annotations left; OpenAPI annotations embedded in your bundle | Steps 3 and 4; the manifest check in Step 6 |
| Operations listed with no descriptions or models | Swagger 1.x annotations left on methods or model classes | Step 3 |
| `NoSuchMethodError: ...CIExceptionFactory.getCIException` | Compiled against a pre-3.11 `ci-api` | Rebuild with `cytoscape.api.version` 3.11 (Step 5) |
| `NullPointerException` where a CI factory or `CyJSONUtil` is used | CyREST not started yet, or a build older than 4.0.0 that doesn't register these services | Look the service up per request (Step 5); use CyREST 4.0.0 or later |
| 500 error with `MessageBodyWriter not found` | The returned type can't be serialized to JSON | Return a POJO, `Map` or `String`, or a `Response` with one of those as its entity |

## Worked examples: the core apps

Four core apps were ported this way, each on a `feature/jakarta` branch cut from the commit that produced its bundled release. Their diffs are working references for each layout and annotation style.

| App | Branched from | Version | Files changed | What was specific to it |
| --- | --- | --- | --- | --- |
| cy-ndex-2 | `develop` | 3.7.0 → 3.8.0 | 18 sources, 1 test, `pom.xml` | Annotated-interface layout. `@ApiImplicitParams` on the CX import became `@RequestBody` with JSON content on its `InputStream` parameter. Test dependency `jersey-common` 2.34 → 3.1.10. `swagger-annotations` excluded from `ndex-java-client`. |
| diffusion | tag `1.6.4` | 1.6.4 → 1.7.0 | 5 sources, `pom.xml` | Annotated-class layout. One method declares path parameters and the body on a single line; the body needs `@RequestBody`, not `@Parameter`. Tests moved from Mockito 1 to Mockito 5. |
| copycat-layout | `cytoscape3.8` | 1.3.1 → 1.4.0 | 5 sources, `pom.xml` | Annotated-class layout, tagged with the core `Layouts` tag. |
| aMatReader | `master` | 1.2.0 → 1.3.0 | 4 sources, `pom.xml` | Annotated-interface layout. An operation documented as returning the JAX-RS `Response` lost its response model rather than documenting `Response` itself. `ci-api` changed to `provided`. |

The distribution's `gui-distribution/assembly/pom.xml` lists the new versions. CyREST 4.0.0 (developed as whiteboardREST) needed two changes for apps to work at all: it now registers `CIResponseFactory`, `CIExceptionFactory`, `CIErrorFactory` and `CyJSONUtil` (as cyREST 3.x did), and it exports `io.swagger.v3.oas.annotations.*` at version 2.2.39, so apps share its annotation classes.

## Appendix: conversion script

[`tools/swagger3.py`](tools/swagger3.py) performs Steps 2 and 3 on the files you give it: it renames `javax.ws.rs` to `jakarta.ws.rs`, converts the Swagger 1.x annotations in the Step 3 table, and replaces the imports. It keeps each file's line endings and changes nothing else. It converted all four core apps; their only hand edits were `@ApiImplicitParams`, which the script reports rather than converts.

```bash
python3 /path/to/cyREST/docs/tools/swagger3.py $(grep -rl --include=*.java -E 'javax\.ws\.rs|io\.swagger\.annotations' src)
git diff        # review every change before building
```

Review the diff: the script decides between `@Parameter` and `@RequestBody` by whether the parameter has a JAX-RS parameter annotation, and it can't judge whether a description still reads well. It requires Python 3.6 or later and no other packages.
