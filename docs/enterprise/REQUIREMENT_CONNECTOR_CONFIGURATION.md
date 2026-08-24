# Requirement Connector Deployment Configuration

Phase 2 requirement connectors are disabled by default. Manual Requirement Studio
entry and normalized JSON import do not require a vendor account. A live provider
becomes available only after a deployment administrator configures all of the
following:

- an exact HTTPS base URL allowlist;
- the projects/scopes and item types/tables that the connector may read;
- a named credential alias whose secret value comes from an environment variable;
- the provider-specific field mapping when defaults do not match the tenant.

The browser and API accept the alias only. They never accept or return a token,
password, environment-variable name, arbitrary header, or arbitrary endpoint.

## Example

The following example is illustrative. Replace every host, project, type, table,
and environment-variable binding with deployment-approved values. Keep secret
values outside YAML.

```yaml
forgetdm:
  requirement-connectors:
    connect-timeout-seconds: 8
    request-timeout-seconds: 20
    dns-timeout-seconds: 3
    max-response-bytes: 2000000
    max-pages: 5
    max-items: 50
    max-item-chars: 50000
    preview-ttl-seconds: 900
    max-concurrent-previews-per-user: 2
    max-concurrent-previews-global: 20
    max-concurrent-previews-per-connector: 4
    providers:
      JIRA_CLOUD:
        enabled: true
        allowed-base-urls:
          - https://company.atlassian.net
        allowed-projects: [PAY]
        allowed-item-types: [Epic, Story]
      AZURE_DEVOPS:
        enabled: true
        allowed-base-urls:
          - https://dev.azure.com/company
        allowed-projects: [Payments]
        allowed-item-types: [Epic, User Story]
      SERVICENOW:
        enabled: true
        allowed-base-urls:
          - https://company.service-now.com
        allowed-projects: [payments]
        allowed-item-types: [rm_epic, rm_story]
      GENERIC_REST:
        enabled: true
        allowed-base-urls:
          - https://requirements.example.com/api
        allowed-projects: [payments]
        allowed-item-types: [epic, story]
        normalized-path: /requirements
    credentials:
      JIRA_PROD_READ:
        environment-variable: FORGETDM_JIRA_READ_TOKEN
        providers: [JIRA_CLOUD]
      AZURE_PROD_READ:
        environment-variable: FORGETDM_AZURE_READ_TOKEN
        providers: [AZURE_DEVOPS]
      SNOW_PROD_READ:
        environment-variable: FORGETDM_SERVICENOW_READ_TOKEN
        providers: [SERVICENOW]
```

For Basic authentication, the connector configuration also contains the service
account username; the credential alias resolves only the password. For Azure
DevOps PAT authentication, the alias resolves the PAT. Bearer aliases resolve an
OAuth access token supplied and rotated by the deployment secret-management
process.

## Provider notes

- **Jira Cloud:** use the Atlassian tenant origin. The caller supplies only a
  project-relative JQL predicate or an allowed issue key; ForgeTDM forces the
  project and response bounds.
- **Azure DevOps:** use the organization base URL. ForgeTDM runs bounded WIQL and
  follows it with bounded work-item batch reads. The configured item-type list is
  required. Phase 2 requires the actual Azure project display name to contain only
  unreserved identifier characters (`A-Z`, `a-z`, `0-9`, `.`, `_`, or `-`). Project
  GUIDs, spaces, Unicode, and encoded path segments are not accepted; broader
  project-name resolution is a later compatibility extension.
- **ServiceNow:** configure the exact readable Agile table names for that
  instance, such as `rm_epic` and `rm_story`. If project, title, description,
  acceptance criteria, revision, status, or updated timestamp use tenant-specific
  fields, supply those logical field-map entries through the manager UI.
- **Generic REST:** the server must return the normalized connector schema from
  the fixed configured path. Callers cannot change that path or submit arbitrary
  request bodies.

## Verification boundary

Remote previews are short-lived, bounded, owner-scoped, and single-use. Import
revalidates the connector version plus each selected external ID, source revision,
and content hash before atomically creating immutable Requirement Studio drafts.
Normalized JSON imports are labeled `API_UNVERIFIED` and remain approval-blocked
until a human resolves the provenance question. Live tenants still require an
environment-specific contract test before production enablement.

Preview admission is leased before DNS, credential resolution, or provider I/O.
The database schema hard-clamps concurrent previews to at most 5 per user, 50 for
the deployment, and 10 per connector even if configuration requests more. Leases
expire after a conservative DNS/connect/response deadline and are released on
success or failure; expired leases plus consumed/expired preview rows are cleaned
up opportunistically. A user may retain at most 20 active preview tokens.
