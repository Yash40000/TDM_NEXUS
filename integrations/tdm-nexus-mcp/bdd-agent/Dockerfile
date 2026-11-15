# Build from integrations/tdm-nexus-mcp as the context:
# docker build -f bdd-agent/Dockerfile -t tdm-nexus-bdd-agent .
FROM node:22-bookworm-slim
RUN apt-get update && apt-get install -y --no-install-recommends python3 python3-venv \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /opt/tdm-nexus-mcp
COPY pyproject.toml ./
COPY tdm_nexus_mcp ./tdm_nexus_mcp
RUN python3 -m venv /opt/tdm-nexus-mcp/.venv \
    && /opt/tdm-nexus-mcp/.venv/bin/pip install --no-cache-dir -e .
COPY js-client ./js-client
COPY bdd-agent ./bdd-agent
WORKDIR /opt/tdm-nexus-mcp/bdd-agent
RUN npm ci --omit=dev && mkdir -p /tmp/tdm-outputs && chown -R node:node /tmp/tdm-outputs
USER node
ENV HOST=0.0.0.0 PORT=8095 OUTPUT_DIR=/tmp/tdm-outputs \
    TDM_NEXUS_MCP_PYTHON=/opt/tdm-nexus-mcp/.venv/bin/python
EXPOSE 8095
CMD ["node", "src/api.js"]
