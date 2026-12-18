/**
 * Copyright 2020 SkillTree
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package skills.tasks.config

import com.github.kagkarlsson.scheduler.Scheduler
import com.github.kagkarlsson.scheduler.SchedulerBuilder
import com.github.kagkarlsson.scheduler.SchedulerName
import com.github.kagkarlsson.scheduler.boot.config.DbSchedulerCustomizer
import com.github.kagkarlsson.scheduler.boot.config.DbSchedulerProperties
import com.github.kagkarlsson.scheduler.serializer.Serializer
import com.github.kagkarlsson.scheduler.task.ExecutionComplete
import com.github.kagkarlsson.scheduler.task.ExecutionOperations
import com.github.kagkarlsson.scheduler.task.FailureHandler
import com.github.kagkarlsson.scheduler.task.Task
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask
import com.github.kagkarlsson.scheduler.task.helper.RecurringTask
import com.github.kagkarlsson.scheduler.task.helper.Tasks
import com.github.kagkarlsson.scheduler.task.schedule.Schedule
import com.github.kagkarlsson.scheduler.task.schedule.Schedules
import groovy.util.logging.Slf4j
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy
import skills.services.admin.UserAchievementExpirationService
import skills.tasks.JsonSerializer
import skills.tasks.data.CatalogFinalizeRequest
import skills.tasks.data.CatalogFinalizeReplayRequest
import skills.tasks.data.CatalogParticipantBackfillRequest
import skills.tasks.data.CatalogSkillDefinitionUpdated
import skills.tasks.data.ExpireUserAchievements
import skills.tasks.data.ImportedSkillAchievement
import skills.tasks.data.ProjectInviteCleanup
import skills.tasks.data.RemoveSkillEventsForUserRequest
import skills.tasks.data.TextInputAiGradingRequest
import skills.tasks.data.UnachievableLevelIdentification
import skills.tasks.executors.CatalogSkillUpdatedTaskExecutor
import skills.tasks.executors.CatalogFinalizeReplayExecutor
import skills.tasks.executors.CatalogParticipantBackfillExecutor
import skills.tasks.executors.ExpireUserAchievementsTaskExecutor
import skills.tasks.executors.FinalizeCatalogSkillsImportExecutor
import skills.tasks.executors.ImportedSkillAchievementTaskExecutor
import skills.tasks.executors.ProjectInviteCleanupTaskExecutor
import skills.tasks.executors.RemoveSkillEventsForAUserExecutor
import skills.tasks.executors.TextInputQuestionAiGradingExecutor
import skills.tasks.executors.UnachievableLevelIdentificationTaskExecutor

import java.time.Duration
import java.time.Instant
import javax.sql.DataSource

@Slf4j
@Configuration
class TaskConfig {

    @Value('#{"${skills.config.taskMaxRetries:6}"}')
    int maxRetries

    @Value('#{"${skills.config.exponentialBackOffSeconds:1}"}')
    int exponentialBackOffSeconds

    @Value('#{"${skills.config.exponentialBackOffRate:2}"}')
    int exponentialBackOffRate

    @Value('#{"${skills.config.inviteCleanupSchedule:DAILY|23:30}"}')
    String projectInviteCleanupSchedule

    @Value('#{"${skills.config.unachievableLevelIdentificationSchedule:DAILY|23:45}"}')
    String unachievableLevelIdentificationSchedule

    @Value('#{"${skills.config.expireUserAchievementsSchedule:DAILY|01:00}"}')
    String expireUserAchievementsSchedule

    @Value('#{"${skills.config.aiGraderMaxRetries:48}"}')
    int aiGraderMaxRetries

    @Value('#{"${skills.config.exponentialBackOffSeconds:1800}"}')
    int aiGraderExponentialBackOffSeconds

    @Value('#{"${skills.config.exponentialBackOffRate:1}"}')
    int aiGraderExponentialBackOffRate


    @Bean
    @ConditionalOnMissingBean(DbSchedulerCustomizer)
    DbSchedulerCustomizer customizer() {
        return new DbSchedulerCustomizer() {
            @Override
            Optional<Serializer> serializer() {
                return Optional.of(new JsonSerializer())
            }
        }
    }

    @Bean
    @ConditionalOnMissingBean(DbSchedulerProperties)
    DbSchedulerProperties dbSchedulerProperties(Environment environment) {
        return Binder.get(environment).bindOrCreate('db-scheduler', DbSchedulerProperties)
    }

    @Bean(initMethod = 'start', destroyMethod = 'stop')
    @ConditionalOnMissingBean(Scheduler)
    Scheduler scheduler(DataSource dataSource, List<Task<?>> tasks, DbSchedulerProperties dbSchedulerProperties, ObjectProvider<DbSchedulerCustomizer> customizerProvider) {
        SchedulerBuilder builder = Scheduler.create(new TransactionAwareDataSourceProxy(dataSource), tasks)
        if (dbSchedulerProperties.threads > 0) {
            builder.threads(dbSchedulerProperties.threads)
        }
        if (dbSchedulerProperties.pollingInterval != null) {
            builder.pollingInterval(dbSchedulerProperties.pollingInterval)
        }
        if (dbSchedulerProperties.heartbeatInterval != null) {
            builder.heartbeatInterval(dbSchedulerProperties.heartbeatInterval)
        }
        if (dbSchedulerProperties.missedHeartbeatsLimit > 0) {
            builder.missedHeartbeatsLimit(dbSchedulerProperties.missedHeartbeatsLimit)
        }
        if (dbSchedulerProperties.schedulerName) {
            builder.schedulerName(new SchedulerName.Fixed(dbSchedulerProperties.schedulerName))
        }
        if (dbSchedulerProperties.tableName) {
            builder.tableName(dbSchedulerProperties.tableName)
        }
        if (dbSchedulerProperties.immediateExecutionEnabled) {
            builder.enableImmediateExecution()
        }
        if (dbSchedulerProperties.deleteUnresolvedAfter != null) {
            builder.deleteUnresolvedAfter(dbSchedulerProperties.deleteUnresolvedAfter)
        }
        if (dbSchedulerProperties.shutdownMaxWait != null) {
            builder.shutdownMaxWait(dbSchedulerProperties.shutdownMaxWait)
        }
        if (dbSchedulerProperties.failureLoggerLevel != null) {
            builder.failureLogging(dbSchedulerProperties.failureLoggerLevel, dbSchedulerProperties.failureLoggerLogStackTrace)
        }
        if (dbSchedulerProperties.alwaysPersistTimestampInUtc) {
            builder.alwaysPersistTimestampInUTC()
        }
        if (dbSchedulerProperties.priorityEnabled) {
            builder.enablePriority()
        }
        DbSchedulerCustomizer customizer = customizerProvider.getIfAvailable()
        if (customizer != null) {
            customizer.serializer().ifPresent({ Serializer serializer ->
                builder.serializer(serializer)
            })
            customizer.schedulerName().ifPresent({ SchedulerName schedulerName ->
                builder.schedulerName(schedulerName)
            })
        }
        return builder.build()
    }

    static class DoNotRetryAsyncTaskException extends RuntimeException {
        DoNotRetryAsyncTaskException(String message) {
            super(message)
        }

        DoNotRetryAsyncTaskException(String message, Throwable cause) {
            super(message, cause)
        }

        DoNotRetryAsyncTaskException(Throwable cause) {
            super(cause)
        }
    }

    static class DontRetryOnNoRetryExceptionHandler<T> implements FailureHandler<T> {
        private static final Logger LOG = LoggerFactory.getLogger(MaxRetriesFailureHandler.class);
        private FailureHandler<T> failureHandler;

        DontRetryOnNoRetryExceptionHandler(FailureHandler<T> failureHandler){
            this.failureHandler = failureHandler;
        }

        @Override
        void onFailure(final ExecutionComplete executionComplete, final ExecutionOperations<T> executionOperations) {
            Throwable t = executionComplete.getCause()?.get()
            if(t instanceof DoNotRetryAsyncTaskException){
                LOG.error("Stopping execution because received DoNotRetryAsyncTaskException.", t);
                executionOperations.stop();
            }else{
                this.failureHandler.onFailure(executionComplete, executionOperations);
            }
        }
    }

    @Bean
    OneTimeTask<CatalogSkillDefinitionUpdated> catalogSkillDefinitionUpdatedOneTimeTask(CatalogSkillUpdatedTaskExecutor catalogSkillUpdatedTaskExecutor) {
        return Tasks.oneTime("catalog-skill-updated", CatalogSkillDefinitionUpdated.class)
                .onFailure(
                        new DontRetryOnNoRetryExceptionHandler(new FailureHandler.MaxRetriesFailureHandler(maxRetries,
                                new FailureHandler.ExponentialBackoffFailureHandler(Duration.ofSeconds(exponentialBackOffSeconds), exponentialBackOffRate)))
                )
                .execute(catalogSkillUpdatedTaskExecutor);
    }

    @Bean
    OneTimeTask<ImportedSkillAchievement> importedSkillAchievementOneTimeTask(ImportedSkillAchievementTaskExecutor importedSkillAchievementTaskExecutor) {
        return Tasks.oneTime("imported-skill-achievement", ImportedSkillAchievement.class)
            .onFailure(new DontRetryOnNoRetryExceptionHandler(new FailureHandler.MaxRetriesFailureHandler(maxRetries,
                    new FailureHandler.ExponentialBackoffFailureHandler(Duration.ofSeconds(exponentialBackOffSeconds), exponentialBackOffRate)))
            )
            .execute(importedSkillAchievementTaskExecutor)
    }

    @Bean
    OneTimeTask<CatalogParticipantBackfillRequest> catalogParticipantBackfillOneTimeTask(CatalogParticipantBackfillExecutor executor) {
        // Retain the durable obligation after failures; ordinary visits never repair or reset retries.
        return Tasks.oneTime('catalog-participant-backfill', CatalogParticipantBackfillRequest)
                .onFailure(new FailureHandler.ExponentialBackoffFailureHandler(Duration.ofSeconds(exponentialBackOffSeconds), exponentialBackOffRate))
                .execute(executor)
    }

    @Bean
    OneTimeTask<CatalogFinalizeRequest> finalizeCatalogImportsOneTimeTask(FinalizeCatalogSkillsImportExecutor finalizeCatalogSkillsImportExecutor) {
        return Tasks.oneTime("finalize-catalog-imports", CatalogFinalizeRequest.class)
                .onFailure(new DontRetryOnNoRetryExceptionHandler(new FailureHandler.MaxRetriesFailureHandler(maxRetries,
                        new FailureHandler.ExponentialBackoffFailureHandler(Duration.ofSeconds(exponentialBackOffSeconds), exponentialBackOffRate)))
                )
                .execute(finalizeCatalogSkillsImportExecutor)
    }
    @Bean
    OneTimeTask<CatalogFinalizeReplayRequest> catalogFinalizeReplayOneTimeTask(CatalogFinalizeReplayExecutor executor) {
        return Tasks.oneTime('catalog-finalize-replay', CatalogFinalizeReplayRequest)
                .onFailure(new DontRetryOnNoRetryExceptionHandler(new FailureHandler.MaxRetriesFailureHandler(maxRetries,
                        new FailureHandler.ExponentialBackoffFailureHandler(Duration.ofSeconds(exponentialBackOffSeconds), exponentialBackOffRate))))
                .execute(executor)
    }

    @Bean
    OneTimeTask<RemoveSkillEventsForUserRequest> removeSkillEventsForAUser(RemoveSkillEventsForAUserExecutor removeSkillEventsForAUserExecutor) {
        return Tasks.oneTime("remove-skill-events-for-user", RemoveSkillEventsForUserRequest.class)
                .onFailure(
                        new DontRetryOnNoRetryExceptionHandler(new FailureHandler.MaxRetriesFailureHandler(maxRetries,
                                new FailureHandler.ExponentialBackoffFailureHandler(Duration.ofSeconds(exponentialBackOffSeconds), exponentialBackOffRate)))
                )
                .execute(removeSkillEventsForAUserExecutor);
    }

    @Bean
    OneTimeTask<TextInputAiGradingRequest> gradeTextInputUsingAi(TextInputQuestionAiGradingExecutor textInputQuestionAiGradingExecutor) {
        return Tasks.oneTime("grade-text-input-using-ai", TextInputAiGradingRequest.class)
                .onFailure(
                        new DontRetryOnNoRetryExceptionHandler(new FailureHandler.MaxRetriesFailureHandler(aiGraderMaxRetries,
                                new FailureHandler.ExponentialBackoffFailureHandler(Duration.ofSeconds(aiGraderExponentialBackOffSeconds), aiGraderExponentialBackOffRate)))
                )
                .execute(textInputQuestionAiGradingExecutor);
    }
    @Bean
    RecurringTask<ProjectInviteCleanup> cleanupProjectInvitesTask(ProjectInviteCleanupTaskExecutor projectInviteCleanupTaskExecutor) {
        //recurring tasks are automatically picked up by the scheduler
        return Tasks.recurring("project-invite-cleanup", Schedules.parseSchedule(projectInviteCleanupSchedule)).execute(projectInviteCleanupTaskExecutor)
    }

    @Bean
    RecurringTask<UnachievableLevelIdentification> identifyUnachievableLevels(UnachievableLevelIdentificationTaskExecutor unachievableLevelIdentificationTaskExecutor) {
        //recurring tasks are automatically picked up by the scheduler
        return Tasks.recurring("unachievable-level-identification", Schedules.parseSchedule(unachievableLevelIdentificationSchedule)).execute(unachievableLevelIdentificationTaskExecutor)
    }

    @Bean
    RecurringTask<ExpireUserAchievements> expireUserAchievements(ExpireUserAchievementsTaskExecutor expireUserAchievementsTaskExecutor) {
        //recurring tasks are automatically picked up by the scheduler
        Schedule schedule = Schedules.parseSchedule(expireUserAchievementsSchedule)
        return Tasks.recurring("expire-user-achievements", schedule)
                .onFailure { ExecutionComplete failure, ExecutionOperations<ExpireUserAchievements> operations ->
                    Instant nextRun = schedule.getNextExecutionTime(failure)
                    if (UserAchievementExpirationService.isLockUnavailable(failure.cause.orElse(null))) {
                        Instant retry = failure.timeDone.plusSeconds(60)
                        if (retry.isBefore(nextRun)) {
                            nextRun = retry
                        }
                    }
                    operations.reschedule(failure, nextRun)
                }
                .execute(expireUserAchievementsTaskExecutor)
    }

    Instant getExpireUserAchievementsTaskExecutionTime(Instant expirationTime) {
        Schedule schedule = Schedules.parseSchedule(expireUserAchievementsSchedule)
        if (schedule.isDisabled()) {
            return null
        }
        Instant now = Instant.now()
        if (expirationTime.isBefore(now)) {
            // the calculated expiration time is in the past, so get the next task execution time
            schedule.getNextExecutionTime(ExecutionComplete.simulatedSuccess(now))
        }
        return schedule.getNextExecutionTime(ExecutionComplete.simulatedSuccess(expirationTime))
    }
}
