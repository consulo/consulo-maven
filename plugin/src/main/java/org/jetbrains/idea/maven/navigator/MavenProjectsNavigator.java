/*
 * Copyright 2000-2017 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jetbrains.idea.maven.navigator;

import consulo.annotation.component.ComponentScope;
import consulo.annotation.component.ServiceAPI;
import consulo.annotation.component.ServiceImpl;
import consulo.application.Application;
import consulo.application.util.concurrent.AppExecutorUtil;
import consulo.component.persist.*;
import consulo.disposer.Disposable;
import consulo.disposer.Disposer;
import consulo.execution.RunManager;
import consulo.execution.event.RunManagerListener;
import consulo.execution.event.RunManagerListenerEvent;
import consulo.application.Application;
import consulo.maven.rt.server.common.server.NativeMavenProjectHolder;
import consulo.project.Project;
import consulo.project.ui.wm.ToolWindowManager;
import consulo.project.ui.wm.ToolWindowManagerListener;
import consulo.ui.Tree;
import consulo.ui.UIAction;
import consulo.ui.annotation.RequiredUIAccess;
import consulo.ui.ex.action.*;
import consulo.ui.ex.content.Content;
import consulo.ui.ex.content.ContentFactory;
import consulo.ui.ex.content.ContentManager;
import consulo.ui.ex.toolWindow.ToolWindow;
import consulo.util.collection.ContainerUtil;
import consulo.util.concurrent.coroutine.Coroutine;
import consulo.util.lang.Pair;
import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.idea.maven.execution.MavenRunner;
import org.jetbrains.idea.maven.navigator.structure.MavenProjectsStructure;
import org.jetbrains.idea.maven.navigator.structure.MavenSimpleNode;
import org.jetbrains.idea.maven.navigator.structure.MavenTreeStructureModel;
import org.jetbrains.idea.maven.project.*;
import org.jetbrains.idea.maven.tasks.MavenShortcutsManager;
import org.jetbrains.idea.maven.tasks.MavenTasksManager;
import org.jetbrains.idea.maven.utils.MavenSimpleProjectComponent;
import org.jetbrains.idea.maven.utils.MavenUtil;

import jakarta.annotation.Nonnull;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

@Singleton
@State(name = "MavenProjectNavigator", storages = {@Storage(StoragePathMacros.WORKSPACE_FILE)})
@ServiceAPI(ComponentScope.PROJECT)
@ServiceImpl
public class MavenProjectsNavigator extends MavenSimpleProjectComponent implements PersistentStateComponentWithAsyncGet<MavenProjectsNavigatorState>, Disposable {
    public static final String TOOL_WINDOW_ID = "Maven";

    private MavenProjectsNavigatorState myState = new MavenProjectsNavigatorState();

    private MavenProjectsManager myProjectsManager;
    private MavenTasksManager myTasksManager;
    private MavenShortcutsManager myShortcutsManager;

    private final Object myRequestLock = new Object();
    private @Nullable CompletableFuture<?> myLastRequest;
    private Tree<MavenSimpleNode> myTree;
    private MavenProjectsStructure myStructure;

    @Nonnull
    public static MavenProjectsNavigator getInstance(Project project) {
        return project.getInstance(MavenProjectsNavigator.class);
    }

    @Inject
    public MavenProjectsNavigator(
        Project project,
        MavenProjectsManager projectsManager,
        MavenTasksManager tasksManager,
        MavenShortcutsManager shortcutsManager
    ) {
        super(project);
        myProjectsManager = projectsManager;
        myTasksManager = tasksManager;
        myShortcutsManager = shortcutsManager;

        if (!project.isDefault()) {
            listenForProjectsChanges();
        }
    }

    @Override
    public Coroutine<?, MavenProjectsNavigatorState> getStateAsync() {
        return UIAction.apply(i -> myState).toCoroutine();
    }

    @Override
    public void loadState(MavenProjectsNavigatorState state) {
        myState = state;
        scheduleStructureUpdate();
    }

    public boolean getGroupModules() {
        return myState.groupStructurally;
    }

    public void setGroupModules(boolean value) {
        if (myState.groupStructurally != value) {
            myState.groupStructurally = value;
            scheduleStructureUpdate();
        }
    }

    public boolean getShowIgnored() {
        return myState.showIgnored;
    }

    public void setShowIgnored(boolean value) {
        if (myState.showIgnored != value) {
            myState.showIgnored = value;
            scheduleStructureUpdate();
        }
    }

    public boolean getShowBasicPhasesOnly() {
        return myState.showBasicPhasesOnly;
    }

    public void setShowBasicPhasesOnly(boolean value) {
        if (myState.showBasicPhasesOnly != value) {
            myState.showBasicPhasesOnly = value;
            scheduleStructureUpdate();
        }
    }

    public boolean getAlwaysShowArtifactId() {
        return myState.alwaysShowArtifactId;
    }

    public void setAlwaysShowArtifactId(boolean value) {
        if (myState.alwaysShowArtifactId != value) {
            myState.alwaysShowArtifactId = value;
            scheduleStructureUpdate();
        }
    }

    public boolean getShowVersions() {
        return myState.showVersions;
    }

    public void setShowVersions(boolean value) {
        if (myState.showVersions != value) {
            myState.showVersions = value;
            scheduleStructureUpdate();
        }
    }

    @TestOnly
    public void initForTests() {
        myStructure = new MavenProjectsStructure(myProject, myProjectsManager, myTasksManager, myShortcutsManager, this);
    }


    @Override
    public void dispose() {
        myProjectsManager = null;
    }

    private void listenForProjectsChanges() {
        myProjectsManager.addProjectsTreeListener(new MyProjectsListener());

        myShortcutsManager.addListener(() -> scheduleStructureRequest(() -> myStructure.updateGoals()));

        myTasksManager.addListener(() -> scheduleStructureRequest(() -> myStructure.updateGoals()));

        MavenRunner.getInstance(myProject).getSettings().addListener(() -> scheduleStructureRequest(() -> myStructure.updateGoals()));

        myProject.getMessageBus().connect().subscribe(RunManagerListener.class, new RunManagerListener() {
            private void changed() {
                scheduleStructureRequest(() -> myStructure.updateRunConfigurations());
            }

            @Override
            public void runConfigurationAdded(@Nonnull RunManagerListenerEvent event) {
                changed();
            }

            @Override
            public void runConfigurationRemoved(@Nonnull RunManagerListenerEvent event) {
                changed();
            }

            @Override
            public void runConfigurationChanged(@Nonnull RunManagerListenerEvent event) {
                changed();
            }

            @Override
            public void beforeRunTasksChanged(RunManagerListenerEvent event) {
                scheduleStructureRequest(() -> myStructure.updateGoals());
            }
        });
    }

    @RequiredUIAccess
    public void initToolWindow(ToolWindow toolWindow) {
        initTree();
        MavenProjectsNavigatorPanel panel = new MavenProjectsNavigatorPanel(myProject, myTree);

        final ContentFactory contentFactory = ContentFactory.getInstance();
        final Content content = contentFactory.createUIContent(panel.getComponent(), "", false);
        ContentManager contentManager = toolWindow.getContentManager();
        contentManager.addContent(content);
        contentManager.setSelectedContent(content, false);

        final ToolWindowManagerListener listener = new ToolWindowManagerListener() {
            boolean wasVisible = false;

            @Override
            public void stateChanged(ToolWindowManager toolWindowManager) {
                if (toolWindow.isDisposed()) {
                    return;
                }
                boolean visible = toolWindow.isVisible();
                if (!visible || wasVisible) {
                    return;
                }
                scheduleStructureUpdate();
                wasVisible = true;
            }
        };
        myProject.getMessageBus().connect(this).subscribe(ToolWindowManagerListener.class, listener);

        // the content is created while the tool window is being shown, so the listener above misses that first show -
        // and projects restored from the tree cache fire no update events which could fill the structure
        scheduleStructureUpdate();

        ActionManager actionManager = ActionManager.getInstance();

        ActionGroup.Builder group = ActionGroup.newImmutableBuilder();
        group.add(actionManager.getAction("Maven.GroupProjects"));
        group.add(actionManager.getAction("Maven.ShowIgnored"));
        group.add(actionManager.getAction("Maven.ShowBasicPhasesOnly"));
        group.add(actionManager.getAction("Maven.AlwaysShowArtifactId"));
        group.add(actionManager.getAction("Maven.ShowVersions"));

        toolWindow.setAdditionalGearActions(group.build());
    }

    @RequiredUIAccess
    private void initTree() {
        myStructure = new MavenProjectsStructure(myProject, myProjectsManager, myTasksManager, myShortcutsManager, this);

        MavenTreeStructureModel model = new MavenTreeStructureModel(myStructure);
        myTree = Tree.create(model);
        Disposer.register(this, myTree.destroyHook());
        myStructure.setUnifiedView(myTree, model);
    }

    @TestOnly
    public MavenProjectsStructure getStructureForTests() {
        return myStructure;
    }

    public void selectInTree(final MavenProject project) {
        scheduleStructureRequest(() -> myStructure.select(project));
    }

    private void scheduleStructureRequest(final Runnable r) {
        if (isUnitTestMode()) {
            if (myStructure != null) {
                r.run();
            }
            return;
        }

        if (myStructure == null) {
            return;
        }

        ToolWindow toolWindow = getToolWindow();
        if (toolWindow == null) {
            return;
        }

        synchronized (myRequestLock) {
            if (myLastRequest == null) {
                // the tree shows the run configurations. Whoever creates their manager can wait for the UI thread,
                // so that one must not be the first to ask for it
                myLastRequest = CompletableFuture.runAsync(
                    () -> RunManager.getInstance(myProject),
                    AppExecutorUtil.getAppExecutorService()
                );
            }
            // one after another, in the order they came
            myLastRequest = myLastRequest.handle((ignored, error) -> {
                if (error == null && !myProject.isDisposedOrDisposeInProgress()) {
                    myProject.getUIAccess().give(() -> {
                        if (toolWindow.isVisible()) {
                            r.run();
                        }
                    });
                }
                return null;
            });
        }
    }

    @Nullable
    public ToolWindow getToolWindow() {
        if (myProject.isDisposedOrDisposeInProgress()) {
            return null;
        }
        return ToolWindowManager.getInstance(myProject).getToolWindow(TOOL_WINDOW_ID);
    }

    private void scheduleStructureUpdate() {
        scheduleStructureRequest(() -> myStructure.update());
    }

    private class MyProjectsListener implements MavenProjectsManager.Listener, MavenProjectsTree.Listener {
        @Override
        public void activated() {
            scheduleStructureUpdate();
        }

        @Override
        public void projectsIgnoredStateChanged(final List<MavenProject> ignored, final List<MavenProject> unignored, boolean fromImport) {
            scheduleStructureRequest(() -> myStructure.updateIgnored(ContainerUtil.concat(ignored, unignored)));
        }

        @Override
        public void profilesChanged() {
            scheduleStructureRequest(() -> myStructure.updateProfiles());
        }

        @Override
        public void projectsUpdated(List<Pair<MavenProject, MavenProjectChanges>> updated, List<MavenProject> deleted) {
            scheduleUpdateProjects(MavenUtil.collectFirsts(updated), deleted);
        }

        @Override
        public void projectResolved(
            Pair<MavenProject, MavenProjectChanges> projectWithChanges,
            NativeMavenProjectHolder nativeMavenProject
        ) {
            scheduleUpdateProjects(Collections.singletonList(projectWithChanges.first), Collections.emptyList());
        }

        @Override
        public void pluginsResolved(MavenProject project) {
            scheduleUpdateProjects(Collections.singletonList(project), Collections.emptyList());
        }

        private void scheduleUpdateProjects(final List<MavenProject> projects, final List<MavenProject> deleted) {
            scheduleStructureRequest(() -> myStructure.updateProjects(projects, deleted));
        }
    }
}
