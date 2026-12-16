#!/usr/bin/env bash

log_options() {
  local label=$1
  shift
  local IFS=,

  if [[ "$DEBUG_MODE" == true ]]; then
    printf '%s=[%s]\n' "$label" "$*"
  else
    printf '%s: %d entries\n' "$label" "$#"
  fi
}

read_config_file() {
  local path=$1

  if [[ ! -f "$path" ]]; then
    printf 'Startup configuration path is not a regular file: %s\n' "$path" >&2
    return 1
  fi
  cat -- "$path"
}

echo "Starting Skills Service"

# Environment options are whitespace-separated. Keep file-supplied options as one argument per line.
IFS=$' \t\n' read -r -d '' -a debug_opts <<< "$DEBUG_OPTS" || true
IFS=$' \t\n' read -r -d '' -a extra_java_opts <<< "$EXTRA_JAVA_OPTS" || true
IFS=$' \t\n' read -r -d '' -a java_opts <<< "$JAVA_OPTS" || true
log_options EXTRA_JAVA_OPTS "${extra_java_opts[@]}"
java_opts=("${extra_java_opts[@]}" "${java_opts[@]}" -Dlogging.file=/logs/webapp.log)

if [[ -z "${JAVA_OPTS_FILES}" ]]; then
  echo "Optional JAVA_OPTS_FILES is not set"
else
  # File lists accept comma- or whitespace-separated paths and glob patterns.
  # shellcheck disable=SC2206
  java_opts_files=(${JAVA_OPTS_FILES//,/ })
  for opts_file in "${java_opts_files[@]}"; do
    printf 'Loading Java environment variables from JAVA_OPTS_FILES=[%s]\n' "$opts_file"
    file_contents=$(read_config_file "$opts_file") || exit 1
    while IFS= read -r line; do
      if [[ -n "$line" ]]; then
        java_opts+=("-D${line}")
      fi
    done <<< "$file_contents"
  done
fi
log_options JAVA_OPTS "${java_opts[@]}"

if [[ -z "${SPRING_PROPS_FILES}" ]]; then
  echo "Optional SPRING_PROPS_FILES is not set"
else
  # As with JAVA_OPTS_FILES, expand globs in the file list only.
  # shellcheck disable=SC2206
  spring_props_files=(${SPRING_PROPS_FILES//,/ })
  for props_file in "${spring_props_files[@]}"; do
    printf 'Loading Spring properties from SPRING_PROPS_FILES=[%s]\n' "$props_file"
    file_contents=$(read_config_file "$props_file") || exit 1
    while IFS= read -r line; do
      if [[ -n "$line" ]]; then
        SPRING_PROPS="${SPRING_PROPS:+${SPRING_PROPS},}${line}"
      fi
    done <<< "$file_contents"
  done
fi

# Support both \n and unescaped commas as property separators.
spring_properties=$(printf '%b\n' "$SPRING_PROPS" | sed -r 's$([^\])[,]\s?$\1\n$g; s$\\,$,$g') || exit 1
spring_props=()
if [[ -n "$spring_properties" ]]; then
  # Normalize line endings for the log only; keep the generated file as-is.
  spring_log=${spring_properties//$'\r\n'/$'\n'}
  mapfile -t spring_props <<< "${spring_log//$'\r'/$'\n'}"
fi
log_options SPRING_PROPS "${spring_props[@]}"
printf '%s\n' "$spring_properties" >> application.properties || exit 1

pid=0
term_handler() {
  echo "SIGTERM handler was called"
  if [ "$pid" -ne 0 ]; then
    # if provided will wait before issuing the kill command,
    # this wait is useful in the distributed deployment when the new requests are stopped, this will
    # then allow some time for the service to honor existing requests before killing it
    if [ -n "${SIGTERM_HANDLER_SLEEP_BEFORE_KILL}" ]; then
      echo "SIGTERM handler: Sleep [${SIGTERM_HANDLER_SLEEP_BEFORE_KILL}] seconds before killing"
      sleep "${SIGTERM_HANDLER_SLEEP_BEFORE_KILL}"
    fi
    echo "exec: kill -SIGTERM $pid"
    kill -SIGTERM "$pid"
    echo "exec: wait $pid"
    wait "$pid"
  fi
  exit 143; # 128 + 15 -- SIGTERM
}
trap term_handler SIGTERM

java "${debug_opts[@]}" "${java_opts[@]}" -jar skills.jar &
pid="$!"
wait "$pid"
