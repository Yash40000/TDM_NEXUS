# ForgeTDM local app environment template.
# Copy to config/local.env.ps1 and edit the local file.

$env:FORGETDM_DB_URL = "jdbc:postgresql://localhost:5433/forgetdm"
$env:FORGETDM_DB_USER = "forgetdm"
$env:FORGETDM_DB_PASS = "forgetdm"
$env:FORGETDM_MASKING_SECRET = "pick-a-long-random-secret"

# Optional app port. Leave blank to use application defaults.
# $env:SERVER_PORT = "8088"

# Optional Data Recipe Kafka destination. Configure only approved topics. Remote brokers require TLS.
# $env:FORGETDM_RECIPE_KAFKA_BOOTSTRAP = "localhost:9092"
# $env:FORGETDM_RECIPE_KAFKA_TOPICS = "scenara.test-data"
# $env:FORGETDM_RECIPE_KAFKA_SECURITY_PROTOCOL = "PLAINTEXT" # loopback only; use SSL or SASL_SSL remotely

# Optional direct HTTP delivery. Only these server-approved endpoints appear in Self-Service.
# Remote endpoints must use HTTPS. Token values stay in a separate environment variable.
# $env:FORGETDM_RECIPE_HTTP_TARGETS_JSON = '[{"id":"qa-api","url":"https://qa.example.test/data","tokenEnv":"SCENARA_QA_API_TOKEN"}]'
# $env:SCENARA_QA_API_TOKEN = Read-Host "QA API token"

# Optional Apache Artemis JMS queue delivery. Remote brokers require sslEnabled=true and trusted TLS setup.
# $env:FORGETDM_RECIPE_JMS_BROKER_URL = "tcp://localhost:61616"
# $env:FORGETDM_RECIPE_JMS_QUEUES = "scenara.test-data"
# $env:FORGETDM_RECIPE_JMS_USER = ""
# $env:FORGETDM_RECIPE_JMS_PASSWORD = ""
