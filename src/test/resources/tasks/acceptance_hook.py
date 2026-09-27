"""Harmless installed-script acceptance fixture: validate run ID and isolated environment."""
import os
import sys
import uuid

assert len(sys.argv) == 2
uuid.UUID(sys.argv[1])
assert not any(k in os.environ for k in ("GROQ_API_KEY", "FORGETDM_DB_PASS", "FORGETDM_MASKING_SECRET", "PATH"))
