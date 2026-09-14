# Link an existing Entity Architecture to an API flow

1. Open API Flow Studio and select the saved workflow.
2. For a published workflow, choose **Edit draft** first.
3. Choose **Link architecture** on the toolbar, or **Flow settings**.
4. Under **Entity Architecture**, choose **Browse Entity Architectures**.
5. Search by name, domain, description or ID and select an accessible architecture.
6. Choose **Apply settings**, then **Save draft**. Validate and publish the flow when ready.

The picker shows publication version/status and workspace application/table counts.
Draft architectures can be linked while designing, but the backend requires a
published architecture before publishing/executing the flow. Run requests freeze
the published architecture version, and execution rechecks access/version.

**Change Entity Architecture** replaces the local link; **Unlink architecture**
removes it from the flow after applying/saving. Neither action modifies or deletes
the architecture. **Open architecture** opens its canvas in a separate tab.

This is the existing governed entity-context link, now discoverable by name rather
than a hidden numeric ID. Linking does not automatically copy tables onto the API
canvas, extract source rows, launch entity provisioning, or replace a managed API
connection. Entity metadata retrieval nodes use the linked published architecture;
HTTP steps still require their configured API routes and input/output mappings.

The same picker is available in Agent Studio's shared Flow settings. Access is
filtered by the existing `/api/entity-architectures` service; browser visibility
does not replace the backend's save/publish/run authorization checks.
