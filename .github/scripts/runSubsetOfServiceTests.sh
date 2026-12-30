#!/bin/bash
usage() { echo "Usage runSubsetOfServiceTests.sh -c <current_run> -t <total_concurrent_runs>" 1>&2; exit 1; }

additionalTestVars=""
while getopts ":c:t:d:" flag;
do
    case "${flag}" in
        c)
          currentRun=${OPTARG}
          ;;
        t)
          totalConcurrent=${OPTARG}
          ;;
        d)
          additionalTestVars=${OPTARG}
          ;;
        *)
          usage
          ;;
    esac
done
if ! [[ "${currentRun}" =~ ^[1-9][0-9]*$ && "${totalConcurrent}" =~ ^[1-9][0-9]*$ ]] || (( currentRun > totalConcurrent )); then
    usage
fi
echo "Running subset of service tests"
echo "Current Run: $currentRun";
echo "Additional Vars: $additionalTestVars";
echo "Total Concurrent: $totalConcurrent";

cd ./src/test/java/
IFS=$'\n'
allTests=($(find . | grep -i -E '(Test[s]?|Spec[s]?|IT)\.(groovy|java)' | sed "s/\.\///g" | sed "s/\//\./g" | sed "s/\.groovy//g" | sed "s/\.java//g" | sort))
unset IFS
cd ../../../

totalNum=${#allTests[@]}
# Spread neighboring suites across shards instead of concentrating entire packages
# (such as the slow catalog suites) in one contiguous shard.
testsInThisRun=()
for (( index=currentRun-1; index<totalNum; index+=totalConcurrent )); do
    testsInThisRun+=("${allTests[index]}")
done
echo "There are [$totalNum] total tests. Run [$currentRun]: running [${#testsInThisRun[@]}] tests using round-robin assignment"
if (( ${#testsInThisRun[@]} == 0 )); then
    echo "No tests assigned to this shard"
    exit 0
fi

# Some service tests request pages or assets served by the dashboard.
requiresDashboard=false

# separate tests that end with IT into another array
# tests that end with IT must be executed with maven-failsafe-plugin
integrationTests=()
serviceTests=()
for testClass in "${testsInThisRun[@]}"
do
  if [[ $testClass =~ .*IT$ ]]; then
    integrationTests+=($testClass)
  else
    serviceTests+=($testClass)
  fi
  case "$testClass" in
    skills.intTests.CachingSpec)
      requiresDashboard=true
      ;;
    skills.intTests.EmailVerificationIT|skills.logging.AccessLogToStdoutIT)
      if [[ "${SPRING_PROFILES_ACTIVE:-}" != 'pki' ]]; then
        requiresDashboard=true
      fi
      ;;
  esac
done
echo "Running [${#serviceTests[@]}] service tests (Spec[s]?) and [${#integrationTests[@]}] integration (IT$) tests."

echo "Service tests:"
count=1;
for testClass in ${serviceTests[@]}
do
  echo "$count: $testClass"
  count=$((count+1))
done

if (( ${#integrationTests[@]} != 0 )); then
  echo "Integration tests:"
  count=1;
  for testClass in ${integrationTests[@]}
  do
    echo "$count: $testClass"
    count=$((count+1))
  done
fi

if [[ "$requiresDashboard" == true ]]; then
    echo 'Building dashboard for service tests'
    # Maven copies dashboard/dist into the service resources before running tests.
    npm --prefix ../dashboard run build || exit $?
else
    npm --prefix ../dashboard run getDashboardVersion || exit $?
fi

IFS=,;
serviceTestsExecString="${serviceTests[*]}"
testPhase="test"
if (( ${#integrationTests[@]} != 0 )); then
  integrationTestsString="${integrationTests[*]}"
  integrationTestsExecString="-Dit.test="$integrationTestsString""
   # verify already includes test; specifying both repeats earlier build phases.
   testPhase="verify"
fi
unset IFS

# An empty -Dtest would select the default suite, not an empty suite.
serviceTestOptions="-Dtest=${serviceTestsExecString}"
if (( ${#serviceTests[@]} == 0 )); then
    serviceTestOptions="-Dtest=NoServiceTestsInThisShard -Dsurefire.failIfNoSpecifiedTests=false"
fi
commandToRun="mvn ${additionalTestVars} ${serviceTestOptions} ${integrationTestsExecString} ${testPhase}"
echo $commandToRun
exec $commandToRun
