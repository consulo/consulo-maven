package consulo.maven.compiler;

import consulo.annotation.component.ExtensionImpl;
import consulo.application.ReadAction;
import consulo.build.ui.BuildViewManager;
import consulo.build.ui.DefaultBuildDescriptor;
import consulo.build.ui.event.BuildEvent;
import consulo.build.ui.event.BuildEventFactory;
import consulo.build.ui.event.FinishBuildEvent;
import consulo.build.ui.event.StartBuildEvent;
import consulo.build.ui.progress.BuildProgress;
import consulo.build.ui.progress.BuildProgressDescriptor;
import consulo.build.ui.progress.BuildProgressListener;
import consulo.compiler.*;
import consulo.compiler.scope.CompileScope;
import consulo.compiler.util.ModuleCompilerUtil;
import consulo.dataContext.DataContext;
import consulo.execution.RunnerAndConfigurationSettings;
import consulo.execution.executor.DefaultRunExecutor;
import consulo.execution.executor.Executor;
import consulo.execution.runner.ExecutionEnvironment;
import consulo.externalSystem.model.task.ExternalSystemTaskId;
import consulo.externalSystem.model.task.ExternalSystemTaskType;
import consulo.localize.LocalizeValue;
import consulo.maven.icon.MavenIconGroup;
import consulo.maven.module.extension.MavenModuleExtension;
import consulo.maven.rt.server.common.model.MavenExplicitProfiles;
import consulo.maven.rt.server.common.model.MavenId;
import consulo.module.Module;
import consulo.module.extension.ModuleExtensionHelper;
import consulo.platform.Platform;
import consulo.process.ExecutionException;
import consulo.process.ProcessHandler;
import consulo.process.ProcessOutputType;
import consulo.process.event.ProcessAdapter;
import consulo.process.event.ProcessEvent;
import consulo.project.Project;
import consulo.util.dataholder.Key;
import jakarta.annotation.Nonnull;
import jakarta.inject.Inject;
import org.jetbrains.idea.maven.buildtool.BuildToolConsoleProcessAdapter;
import org.jetbrains.idea.maven.buildtool.MavenBuildEventProcessor;
import org.jetbrains.idea.maven.execution.MavenCommandLineState;
import org.jetbrains.idea.maven.execution.MavenRunConfiguration;
import org.jetbrains.idea.maven.execution.MavenRunConfigurationType;
import org.jetbrains.idea.maven.execution.MavenRunner;
import org.jetbrains.idea.maven.execution.MavenRunnerParameters;
import org.jetbrains.idea.maven.execution.MavenRunnerSettings;
import org.jetbrains.idea.maven.execution.build.DelegateBuildRunner;
import org.jetbrains.idea.maven.execution.run.MavenBuildHandlerFilterSpyWrapper;
import org.jetbrains.idea.maven.localize.MavenLocalize;
import org.jetbrains.idea.maven.localize.MavenRunnerLocalize;
import org.jetbrains.idea.maven.project.MaveOverrideCompilerPolicy;
import org.jetbrains.idea.maven.project.MavenGeneralSettings;
import org.jetbrains.idea.maven.project.MavenProject;
import org.jetbrains.idea.maven.project.MavenProjectsManager;
import org.jetbrains.idea.maven.utils.MavenUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * @author VISTALL
 * @since 18/04/2023
 */
@ExtensionImpl
public class MavenCompilerRunner implements CompilerRunner {
    private static final YesResult YES = new YesResult(MavenIconGroup.mavenbuild());

    private final Project myProject;
    private final ModuleExtensionHelper myModuleExtensionHelper;
    private final BuildViewManager myBuildViewManager;
    private final BuildEventFactory myBuildEventFactory;

    @Inject
    public MavenCompilerRunner(Project project,
                               ModuleExtensionHelper moduleExtensionHelper,
                               BuildViewManager buildViewManager,
                               BuildEventFactory buildEventFactory) {
        myProject = project;
        myModuleExtensionHelper = moduleExtensionHelper;
        myBuildViewManager = buildViewManager;
        myBuildEventFactory = buildEventFactory;
    }

    @Nonnull
    @Override
    public LocalizeValue getName() {
        return MavenLocalize.mavenName();
    }

    @Nonnull
    @Override
    public Result checkAvailable(@Nonnull DataContext dataContext) {
        if (!myModuleExtensionHelper.hasModuleExtension(MavenModuleExtension.class)) {
            return NO;
        }

        MavenGeneralSettings generalSettings = MavenProjectsManager.getInstance(myProject).getGeneralSettings();
        if (generalSettings.getOverrideCompilePolicy() == MaveOverrideCompilerPolicy.DISABLED) {
            return NO;
        }

        return YES;
    }

    @Override
    public boolean build(CompileDriver compileDriver, CompileContextEx context, BuildProgress<BuildProgressDescriptor> buildProgress, boolean isRebuild, boolean forceCompile, boolean onlyCheckStatus) throws ExitException {
        MavenGeneralSettings generalSettings = MavenProjectsManager.getInstance(myProject).getGeneralSettings();
        if (generalSettings.getOverrideCompilePolicy() == MaveOverrideCompilerPolicy.DISABLED) {
            // must be never entered due #isAvailable() check
            return false;
        }

        MavenProjectsManager mavenProjectsManager = MavenProjectsManager.getInstance(myProject);
        MavenExplicitProfiles explicitProfiles = mavenProjectsManager.getExplicitProfiles();

        CompileScope compileScope = context.getCompileScope();
        List<String> goals = new ArrayList<>();
        switch (generalSettings.getOverrideCompilePolicy()) {
            case BY_COMPILE:
                goals.add("compile");
                if (compileScope.includeTestScope()) {
                    goals.add("test-compile");
                }
                break;
            case BY_PACKAGE:
                goals.add("package");
                break;
        }

        List<Module> modules = new ArrayList<>(List.of(compileScope.getAffectedModules()));
        ModuleCompilerUtil.sortModules(context.getProject(), modules);

        goals.add("-pl");
        StringBuilder builder = new StringBuilder();
        int i = 0;
        for (Module module : modules) {
            MavenProject mavenProject = mavenProjectsManager.findProject(module);
            if (mavenProject == null) {
                continue;
            }

            MavenId mavenId = mavenProject.getMavenId();

            if (i != 0) {
                builder.append(",");
            }

            builder.append(mavenId.getGroupId()).append(":").append(mavenId.getArtifactId());

            i++;
        }

        goals.add(builder.toString());

        // -am -amd
        goals.add("-am");

        List<MavenProject> rootProjects = mavenProjectsManager.getRootProjects();
        if (rootProjects.isEmpty()) {
            // sometimes when project was failed to import
            return false;
        }

        MavenProject mavenProject = rootProjects.get(0);

        MavenRunnerParameters params = new MavenRunnerParameters(true, mavenProject.getDirectory(), goals, explicitProfiles);
        params.setResolveToWorkspace(true);

        MavenRunnerSettings settings = MavenRunner.getInstance(myProject).getSettings().clone();
        // do not allow run tests while compilation
        settings.setSkipTests(true);

        RunnerAndConfigurationSettings configurationSettings = MavenRunConfigurationType.createRunnerAndConfigurationSettings(
            null,
            settings,
            params,
            myProject,
            MavenRunConfigurationType.generateName(myProject, params),
            true
        );
        MavenRunConfiguration configuration = (MavenRunConfiguration) configurationSettings.getConfiguration();
        Executor executor = DefaultRunExecutor.getRunExecutorInstance();
        ExecutionEnvironment environment =
            new ExecutionEnvironment(executor, DelegateBuildRunner.getDelegateRunner(), configurationSettings, myProject);

        MavenCommandLineState state;
        ProcessHandler processHandler;
        try {
            state = (MavenCommandLineState) configuration.getState(executor, environment);
            processHandler = ReadAction.compute(state::startMavenProcess);
        }
        catch (ExecutionException e) {
            context.newError(LocalizeValue.join(
                MavenRunnerLocalize.notificationTitleFailedToExecuteMavenGoal(),
                LocalizeValue.colon(),
                LocalizeValue.space(),
                LocalizeValue.of(e)
            )).add();
            return true;
        }

        ExternalSystemTaskId taskId = ExternalSystemTaskId.create(MavenUtil.SYSTEM_ID, ExternalSystemTaskType.EXECUTE_TASK, myProject);
        DefaultBuildDescriptor descriptor = new DefaultBuildDescriptor(
            taskId,
            LocalizeValue.of(configuration.getName()),
            myProject.getBasePath(),
            System.currentTimeMillis()
        );
        Function<String, String> targetFileMapper =
            path -> path != null && Platform.current().os().isWindows() && path.charAt(0) == '/' ? path.substring(1) : path;

        MavenBuildEventProcessor eventProcessor = new MavenBuildEventProcessor(
            configuration,
            new ChildBuildListener(myBuildViewManager, myBuildEventFactory, buildProgress.getId()),
            descriptor,
            taskId,
            targetFileMapper,
            null,
            state.useMaven4()
        );
        processHandler.addProcessListener(new BuildToolConsoleProcessAdapter(eventProcessor));

        MavenBuildOutputParser parser = new MavenBuildOutputParser(context);
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean success = new AtomicBoolean(true);

        new MavenBuildHandlerFilterSpyWrapper(processHandler, state.useMaven4(), false).addProcessListener(new ProcessAdapter() {
            @Override
            public void onTextAvailable(ProcessEvent event, Key outputType) {
                buildProgress.output(event.getText(), !ProcessOutputType.isStderr(outputType));
                parser.accept(event.getText());
            }

            @Override
            public void processTerminated(ProcessEvent event) {
                success.set(event.getExitCode() == 0);
                latch.countDown();
            }
        });

        processHandler.startNotify();

        try {
            latch.await();
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        mavenProjectsManager.updateProjectTargetFoldersAndWait();

        parser.flush();
        if (!success.get() && parser.getErrorCount() == 0) {
            context.newError(LocalizeValue.localizeTODO("Maven compilation failed")).add();
        }

        return true;
    }

    private static final class ChildBuildListener implements BuildProgressListener {
        private final BuildProgressListener myDelegate;
        private final BuildEventFactory myBuildEventFactory;
        private final Object myParentBuildId;
        private LocalizeValue myTitle = LocalizeValue.empty();

        private ChildBuildListener(BuildProgressListener delegate, BuildEventFactory buildEventFactory, Object parentBuildId) {
            myDelegate = delegate;
            myBuildEventFactory = buildEventFactory;
            myParentBuildId = parentBuildId;
        }

        @Override
        public void onEvent(Object buildId, BuildEvent event) {
            myDelegate.onEvent(myParentBuildId, asChildEvent(event));
        }

        private BuildEvent asChildEvent(BuildEvent event) {
            if (event instanceof StartBuildEvent startBuildEvent) {
                myTitle = startBuildEvent.getBuildDescriptor().getTitle();
                return myBuildEventFactory.createStartEvent(event.getId(), myParentBuildId, event.getEventTime(), myTitle);
            }
            if (event instanceof FinishBuildEvent finishBuildEvent) {
                return myBuildEventFactory.createFinishEvent(
                    event.getId(),
                    myParentBuildId,
                    event.getEventTime(),
                    myTitle,
                    finishBuildEvent.getResult()
                );
            }
            return event;
        }
    }
}
