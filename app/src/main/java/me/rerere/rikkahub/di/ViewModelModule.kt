package me.rerere.rikkahub.di

import me.rerere.rikkahub.ui.activity.TextSelectionVM
import me.rerere.rikkahub.ui.pages.assistant.AssistantVM
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantDetailVM
import me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceVM
import me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceDetailVM
import me.rerere.rikkahub.ui.pages.assistant.groupchat.GroupChatTemplateDetailVM
import me.rerere.rikkahub.ui.pages.assistant.scheduled.AssistantScheduledTaskEditVM
import me.rerere.rikkahub.ui.pages.assistant.scheduled.AssistantScheduledTasksVM
import me.rerere.rikkahub.ui.pages.backup.BackupVM
import me.rerere.rikkahub.ui.pages.chat.ChatVM
import me.rerere.rikkahub.ui.pages.developer.DeveloperVM
import me.rerere.rikkahub.ui.pages.imggen.ImgGenVM
import me.rerere.rikkahub.ui.pages.mediacreation.MediaCreationSessionsVM
import me.rerere.rikkahub.ui.pages.mediacreation.MediaCreationVM
import me.rerere.rikkahub.ui.pages.logs.RequestLogsVM
import me.rerere.rikkahub.ui.pages.logs.RequestLogDetailVM
import me.rerere.rikkahub.ui.pages.setting.SettingVM
import me.rerere.rikkahub.ui.pages.share.handler.ShareHandlerVM
import me.rerere.rikkahub.ui.pages.menu.MenuVM
import me.rerere.rikkahub.ui.pages.storage.StorageCategoryVM
import me.rerere.rikkahub.ui.pages.storage.StorageManagerVM
import me.rerere.rikkahub.ui.pages.translator.TranslatorVM
import me.rerere.rikkahub.ui.pages.project.ProjectDetailVM
import org.koin.core.module.dsl.viewModel
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.module

val viewModelModule = module {
    viewModel<ChatVM> { params ->
        ChatVM(
            id = params.get(),
            initialProjectId = runCatching { params.getOrNull<kotlin.uuid.Uuid>() }.getOrNull(),
            context = get(),
            settingsStore = get(),
            readPositionStore = get(),
            conversationRepo = get(),
            projectRepo = get(),
            chatService = get(),
            updateChecker = get(),
            analytics = get(),
            appScope = get(),
            modelQuotaRepo = get(),
            liveSessionCoordinator = get(),
        )
    }
    viewModelOf(::SettingVM)
    viewModelOf(::AssistantVM)
    viewModelOf(::WorkspaceVM)
    viewModel<WorkspaceDetailVM> {
        WorkspaceDetailVM(
            workspaceId = it.get(),
            repository = get(),
            safRepository = get(),
            context = get(),
        )
    }
    viewModel<GroupChatTemplateDetailVM> {
        GroupChatTemplateDetailVM(
            id = it.get(),
            settingsStore = get(),
        )
    }
    viewModel<ProjectDetailVM> { params ->
        ProjectDetailVM(
            id = params.get(),
            projectRepo = get(),
            workspaceRepository = get(),
            settingsStore = get(),
            chatService = get(),
            memoryRepository = get(),
            memorySummaryRepository = get(),
            memorySummaryRequirementChangeService = get(),
            context = get(),
        )
    }
    viewModel<AssistantDetailVM> {
        AssistantDetailVM(
            id = it.get(),
            settingsStore = get(),
            memoryRepository = get(),
            memorySummaryRepository = get(),
            memoryRetrievalService = get(),
            conversationRepository = get(),
            projectRepository = get(),
            context = get(),
            chatEpisodeDAO = get(),
            memorySummaryRequirementChangeService = get(),
        )
    }
    viewModelOf(::TranslatorVM)
    viewModel<ShareHandlerVM> {
        ShareHandlerVM(
            text = it.get(),
            settingsStore = get(),
        )
    }
    viewModelOf(::BackupVM)
    viewModelOf(::ImgGenVM)
    viewModelOf(::MediaCreationSessionsVM)
    viewModel<MediaCreationVM> { params ->
        MediaCreationVM(
            id = params.get(),
            context = get(),
            settingsStore = get(),
            repository = get(),
            service = get(),
            appScope = get(),
        )
    }
    viewModelOf(::RequestLogsVM)
    viewModel<RequestLogDetailVM> {
        RequestLogDetailVM(
            id = it.get(),
            requestLogManager = get(),
        )
    }
    viewModel {
        DeveloperVM(
            aiLoggingManager = get(),
            settingsStore = get(),
            context = get(),
            updateChecker = get(),
            memoryRepository = get(),
            memorySummaryRepository = get(),
        )
    }
    viewModelOf(::MenuVM)
    viewModelOf(::TextSelectionVM)
    viewModelOf(::StorageManagerVM)
    viewModel<StorageCategoryVM> {
        StorageCategoryVM(
            categoryKey = it.get(),
            settingsStore = get(),
            storageRepo = get(),
        )
    }

    viewModel<AssistantScheduledTasksVM> {
        AssistantScheduledTasksVM(
            assistantId = it.get(),
            settingsStore = get(),
            taskDao = get(),
            scheduler = get(),
        )
    }

    viewModel<AssistantScheduledTaskEditVM> {
        AssistantScheduledTaskEditVM(
            assistantId = it.get(),
            taskId = it.getOrNull(),
            taskDao = get(),
            scheduler = get(),
        )
    }
}
