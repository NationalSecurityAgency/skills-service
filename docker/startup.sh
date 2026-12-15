#!/usr/bin/env bash

print_and_mask() {
  local label=$1
  shift
  local prop key
  local -a props=()
  local IFS=,

  for prop in "$@"; do
    key=${prop%%=*}
    if [[ "$DEBUG_MODE" != true && "$prop" == *=* &&
      ( "$key" == *[Pp][Aa][Ss][Ss]* || "$key" == *client-secret* ) ]]; then
      prop="${key}=******"
    fi
    props+=("$prop")
  done
  printf '%s=[%s]\n' "$label" "${props[*]}"
}

echo "Starting Skills Service"

# Environment options are whitespace-separated. Keep file-supplied options as one argument per line.
IFS=$' \t\n' read -r -d '' -a debug_opts <<< "$DEBUG_OPTS" || true
IFS=$' \t\n' read -r -d '' -a extra_java_opts <<< "$EXTRA_JAVA_OPTS" || true
IFS=$' \t\n' read -r -d '' -a java_opts <<< "$JAVA_OPTS" || true
print_and_mask EXTRA_JAVA_OPTS "${extra_java_opts[@]}"
java_opts=("${extra_java_opts[@]}" "${java_opts[@]}" -Dlogging.file=/logs/webapp.log)

if [[ -z "${JAVA_OPTS_FILES}" ]]; then
  echo "Optional JAVA_OPTS_FILES is not set"
else
  IFS=$' \t\n,' read -r -d '' -a java_opts_files <<< "$JAVA_OPTS_FILES" || true
  for opts_file in "${java_opts_files[@]}"; do
    [[ -n "$opts_file" ]] || continue
    printf 'Loading Java environment variables from JAVA_OPTS_FILES=[%s]\n' "$opts_file"
    while IFS= read -r line || [[ -n "$line" ]]; do
      if [[ -n "$line" ]]; then
        java_opts+=("-D${line}")
      fi
    done < "$opts_file" || exit 1
  done
fi
print_and_mask JAVA_OPTS "${java_opts[@]}"

if [[ -z "${SPRING_PROPS_FILES}" ]]; then
  echo "Optional SPRING_PROPS_FILES is not set"
else
  IFS=$' \t\n,' read -r -d '' -a spring_props_files <<< "$SPRING_PROPS_FILES" || true
  for props_file in "${spring_props_files[@]}"; do
    [[ -n "$props_file" ]] || continue
    printf 'Loading Spring properties from SPRING_PROPS_FILES=[%s]\n' "$props_file"
    while IFS= read -r line || [[ -n "$line" ]]; do
      if [[ -n "$line" ]]; then
        SPRING_PROPS="${SPRING_PROPS:+${SPRING_PROPS},}${line}"
      fi
    done < "$props_file" || exit 1
  done
fi

# Support both \n and unescaped commas as property separators.
spring_properties=$(printf '%b\n' "$SPRING_PROPS" | sed -r 's$([^\])[,]\s?$\1\n$g; s$\\,$,$g') || exit 1
mapfile -t spring_props <<< "$spring_properties"
print_and_mask SPRING_PROPS "${spring_props[@]}"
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
