#!/usr/bin/env bash
# Keep the repository entry point on the same lifecycle implementation.
exec /bin/bash "$(dirname -- "$0")/PipelineApplications/start_bumochi_pipeline.sh" "$@"
