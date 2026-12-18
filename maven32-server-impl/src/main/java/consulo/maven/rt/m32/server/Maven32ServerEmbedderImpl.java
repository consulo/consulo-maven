/*
 * Copyright 2000-2015 JetBrains s.r.o.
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
package consulo.maven.rt.m32.server;

import consulo.maven.rt.m3.common.server.*;
import consulo.maven.rt.m3.common.server.embedder.MavenExecutionResult;
import consulo.maven.rt.m3.common.server.embedder.*;
import consulo.maven.rt.m32.server.embedder.CustomMaven32ArtifactResolver;
import consulo.maven.rt.server.common.model.*;
import consulo.maven.rt.server.common.server.*;
import consulo.maven.rt.server.common.util.MavenFileUtil;
import consulo.maven.rt.server.common.util.MavenStringUtil;
import org.apache.maven.*;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.InvalidRepositoryException;
import org.apache.maven.artifact.factory.ArtifactFactory;
import org.apache.maven.artifact.metadata.ArtifactMetadataSource;
import org.apache.maven.artifact.repository.ArtifactRepository;
import org.apache.maven.artifact.repository.ArtifactRepositoryFactory;
import org.apache.maven.artifact.repository.metadata.RepositoryMetadataManager;
import org.apache.maven.artifact.resolver.*;
import org.apache.maven.cli.MavenCli;
import org.apache.maven.execution.*;
import org.apache.maven.model.Activation;
import org.apache.maven.model.Model;
import org.apache.maven.model.Plugin;
import org.apache.maven.model.Profile;
import org.apache.maven.model.interpolation.ModelInterpolator;
import org.apache.maven.model.interpolation.StringSearchModelInterpolator;
import org.apache.maven.model.path.DefaultUrlNormalizer;
import org.apache.maven.model.path.UrlNormalizer;
import org.apache.maven.model.profile.DefaultProfileInjector;
import org.apache.maven.plugin.LegacySupport;
import org.apache.maven.plugin.PluginDescriptorCache;
import org.apache.maven.plugin.internal.PluginDependenciesResolver;
import org.apache.maven.profiles.activation.*;
import org.apache.maven.project.ProjectDependenciesResolver;
import org.apache.maven.project.*;
import org.apache.maven.project.inheritance.DefaultModelInheritanceAssembler;
import org.apache.maven.project.interpolation.AbstractStringBasedModelInterpolator;
import org.apache.maven.project.interpolation.ModelInterpolationException;
import org.apache.maven.project.path.DefaultPathTranslator;
import org.apache.maven.project.path.PathTranslator;
import org.apache.maven.project.validation.ModelValidationResult;
import org.apache.maven.repository.RepositorySystem;
import org.apache.maven.session.scope.internal.SessionScope;
import org.apache.maven.settings.Settings;
import org.apache.maven.settings.building.*;
import org.apache.maven.shared.dependency.tree.DependencyNode;
import org.apache.maven.shared.dependency.tree.DependencyTreeResolutionListener;
import org.codehaus.plexus.DefaultPlexusContainer;
import org.codehaus.plexus.PlexusContainer;
import org.codehaus.plexus.classworlds.ClassWorld;
import org.codehaus.plexus.component.repository.exception.ComponentLookupException;
import org.codehaus.plexus.context.ContextException;
import org.codehaus.plexus.context.DefaultContext;
import org.codehaus.plexus.logging.BaseLoggerManager;
import org.codehaus.plexus.logging.Logger;
import org.codehaus.plexus.personality.plexus.lifecycle.phase.InitializationException;
import org.eclipse.aether.DefaultRepositorySystemSession;
import org.eclipse.aether.RepositorySystemSession;
import org.eclipse.aether.util.artifact.JavaScopes;
import org.eclipse.aether.resolution.DependencyResult;
import org.eclipse.aether.resolution.DependencyRequest;
import org.eclipse.aether.graph.Exclusion;
import org.eclipse.aether.collection.CollectRequest;
import org.apache.maven.artifact.handler.manager.ArtifactHandlerManager;
import org.apache.maven.artifact.handler.ArtifactHandler;
import org.apache.maven.RepositoryUtils;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.internal.impl.DefaultArtifactResolver;
import org.eclipse.aether.internal.impl.DefaultRepositorySystem;
import org.eclipse.aether.repository.LocalRepositoryManager;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.resolution.ArtifactRequest;
import org.eclipse.aether.resolution.ArtifactResult;
import org.eclipse.aether.util.graph.visitor.PreorderNodeListGenerator;

import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Overridden maven components:
 * <p/>
 * maven-compat:
 * org.jetbrains.idea.maven.server.embedder.CustomMaven3RepositoryMetadataManager <-> org.apache.maven.artifact.repository.metadata.DefaultRepositoryMetadataManager
 * org.jetbrains.idea.maven.server.embedder.CustomMaven3ArtifactResolver <-> org.apache.maven.artifact.resolver.DefaultArtifactResolver
 * org.jetbrains.idea.maven.server.embedder.CustomMaven3ModelInterpolator <-> org.apache.maven.project.interpolation.StringSearchModelInterpolator
 * <p/>
 * maven-core:
 * org.jetbrains.idea.maven.server.embedder.CustomMaven3ArtifactFactory <-> org.apache.maven.artifact.factory.DefaultArtifactFactory
 * org.jetbrains.idea.maven.server.embedder.CustomPluginDescriptorCache <-> org.apache.maven.plugin.DefaultPluginDescriptorCache
 * <p/>
 * maven-model-builder:
 * org.jetbrains.idea.maven.server.embedder.CustomMaven3ModelInterpolator2 <-> org.apache.maven.model.interpolation.StringSearchModelInterpolator
 */
public class Maven32ServerEmbedderImpl extends Maven3ServerEmbedder {

    @Nonnull
    private final DefaultPlexusContainer myContainer;
    @Nonnull
    private final Settings myMavenSettings;

    private final ArtifactRepository myLocalRepository;
    private final Maven3ServerConsoleLogger myConsoleWrapper;

    private final Properties mySystemProperties;

    private volatile MavenServerProgressIndicator myCurrentIndicator;

    private MavenWorkspaceMap myWorkspaceMap;

    private Date myBuildStartTime;

    private boolean myAlwaysUpdateSnapshots;

    public Maven32ServerEmbedderImpl(MavenServerSettings settings) throws RemoteException {
        super(settings);

        File mavenHome = settings.getMavenHome();
        if (mavenHome != null) {
            System.setProperty("maven.home", mavenHome.getPath());
        }

        myConsoleWrapper = new Maven3ServerConsoleLogger();
        myConsoleWrapper.setThreshold(settings.getLoggingLevel());

        try {
            Maven3Sl4jLoggerWrapper.setCurrentWrapper(myConsoleWrapper);
        }
        catch (Exception ignored) {
        }

        ClassWorld classWorld = new ClassWorld("plexus.core", Thread.currentThread().getContextClassLoader());
        MavenCli cli = new MavenCli(classWorld) {
            @Override
            protected void customizeContainer(PlexusContainer container) {
                ((DefaultPlexusContainer) container).setLoggerManager(new BaseLoggerManager() {
                    @Override
                    protected Logger createLogger(String s) {
                        return myConsoleWrapper;
                    }
                });
            }
        };

        SettingsBuilder settingsBuilder = null;
        Class cliRequestClass;
        try {
            cliRequestClass = MavenCli.class.getClassLoader().loadClass("org.apache.maven.cli.MavenCli$CliRequest");
        }
        catch (ClassNotFoundException e) {
            try {
                cliRequestClass = MavenCli.class.getClassLoader().loadClass("org.apache.maven.cli.CliRequest");
                // initialize maven.multiModuleProjectDirectory property to avoid failure in org.apache.maven.cli.MavenCli#initialize method
                System.setProperty("maven.multiModuleProjectDirectory", new File("").getPath());
                settingsBuilder = new DefaultSettingsBuilderFactory().newInstance();
            }
            catch (ClassNotFoundException e1) {
                throw new RuntimeException("unable to find maven CliRequest class");
            }
        }

        Object cliRequest;
        try {
            List<String> commandLineOptions = new ArrayList<String>(settings.getUserProperties().size());
            for (Map.Entry<Object, Object> each : settings.getUserProperties().entrySet()) {
                commandLineOptions.add("-D" + each.getKey() + "=" + each.getValue());
            }

            if (settings.getLoggingLevel() == MavenServerConsole.LEVEL_DEBUG) {
                commandLineOptions.add("-X");
                commandLineOptions.add("-e");
            }
            else if (settings.getLoggingLevel() == MavenServerConsole.LEVEL_DISABLED) {
                commandLineOptions.add("-q");
            }

            String mavenEmbedderCliOptions = System.getProperty(MavenServerEmbedder.MAVEN_EMBEDDER_CLI_ADDITIONAL_ARGS);
            if (mavenEmbedderCliOptions != null) {
                commandLineOptions.addAll(MavenStringUtil.splitHonorQuotes(mavenEmbedderCliOptions, ' '));
            }
            if (commandLineOptions.contains("-U") || commandLineOptions.contains("--update-snapshots")) {
                myAlwaysUpdateSnapshots = true;
            }

            //noinspection unchecked
            Constructor constructor = cliRequestClass.getDeclaredConstructor(String[].class, ClassWorld.class);
            constructor.setAccessible(true);
            //noinspection SSBasedInspection
            cliRequest = constructor.newInstance(commandLineOptions.toArray(new String[commandLineOptions.size()]), classWorld);

            for (String each : new String[]{
                "initialize",
                "cli",
                "logging",
                "properties",
                "container"
            }) {
                Method m = MavenCli.class.getDeclaredMethod(each, cliRequestClass);
                m.setAccessible(true);
                m.invoke(cli, cliRequest);
            }
        }
        catch (Exception e) {
            throw new RuntimeException(e);
        }

        // reset threshold
        try {
            Method m = MavenCli.class.getDeclaredMethod("container", cliRequestClass);
            m.setAccessible(true);
            myContainer = (DefaultPlexusContainer) m.invoke(cli, cliRequest);
        }
        catch (Exception e) {
            throw new RuntimeException(e);
        }

        myContainer.getLoggerManager().setThreshold(settings.getLoggingLevel());

        mySystemProperties = FieldAccessor.get(cliRequestClass, cliRequest, "systemProperties");

        if (settings.getProjectJdk() != null) {
            mySystemProperties.setProperty("java.home", settings.getProjectJdk());
        }

        if (settingsBuilder == null) {
            settingsBuilder = FieldAccessor.get(MavenCli.class, cli, "settingsBuilder");
        }

        myMavenSettings = buildSettings(settingsBuilder, settings, mySystemProperties, FieldAccessor.<Properties>get(cliRequestClass, cliRequest, "userProperties"));

        myLocalRepository = createLocalRepository();
    }

    private static Settings buildSettings(SettingsBuilder builder, MavenServerSettings settings, Properties systemProperties, Properties userProperties) throws RemoteException {
        SettingsBuildingRequest settingsRequest = new DefaultSettingsBuildingRequest();
        settingsRequest.setGlobalSettingsFile(settings.getGlobalSettingsFile());
        settingsRequest.setUserSettingsFile(settings.getUserSettingsFile());
        settingsRequest.setSystemProperties(systemProperties);
        settingsRequest.setUserProperties(userProperties);

        Settings result = new Settings();
        try {
            result = builder.build(settingsRequest).getEffectiveSettings();
        }
        catch (SettingsBuildingException e) {
            Maven3ServerGlobals.getLogger().info(e);
        }

        result.setOffline(settings.isOffline());

        if (settings.getLocalRepository() != null) {
            result.setLocalRepository(settings.getLocalRepository().getPath());
        }

        if (result.getLocalRepository() == null) {
            result.setLocalRepository(new File(System.getProperty("user.home"), ".m2/repository").getPath());
        }

        return result;
    }

    private static void warn(String message, Throwable e) {
        try {
            Maven3ServerGlobals.getLogger().warn(new RuntimeException(message, e));
        }
        catch (RemoteException e1) {
            throw new RuntimeException(e1);
        }
    }

    private static MavenExecutionResult handleException(Throwable e) {
        if (e instanceof Error) {
            throw (Error) e;
        }

        return new MavenExecutionResult(null, Collections.singletonList((Exception) e));
    }

    private static Collection<String> collectActivatedProfiles(MavenProject mavenProject) throws RemoteException {
        // for some reason project's active profiles do not contain parent's profiles - only local and settings'.
        // parent's profiles do not contain settings' profiles.

        List<Profile> profiles = new ArrayList<Profile>();
        try {
            while (mavenProject != null) {
                profiles.addAll(mavenProject.getActiveProfiles());
                mavenProject = mavenProject.getParent();
            }
        }
        catch (Exception e) {
            // don't bother user if maven failed to build parent project
            Maven3ServerGlobals.getLogger().info(e);
        }
        return collectProfilesIds(profiles);
    }

    private static List<Exception> filterExceptions(List<Throwable> list) {
        for (Throwable throwable : list) {
            if (!(throwable instanceof Exception)) {
                throw new RuntimeException(throwable);
            }
        }

        return (List<Exception>) ((List) list);
    }

    public static MavenModel interpolateAndAlignModel(MavenModel model, File basedir) throws RemoteException {
        Model result = MavenModelConverter.toNativeModel(model);
        result = doInterpolate(result, basedir);

        PathTranslator pathTranslator = new DefaultPathTranslator();
        pathTranslator.alignToBaseDirectory(result, basedir);

        return MavenModelConverter.convertModel(result, null);
    }

    public static MavenModel assembleInheritance(MavenModel model, MavenModel parentModel) throws RemoteException {
        Model result = MavenModelConverter.toNativeModel(model);
        new DefaultModelInheritanceAssembler().assembleModelInheritance(result, MavenModelConverter.toNativeModel(parentModel));
        return MavenModelConverter.convertModel(result, null);
    }

    public static ProfileApplicationResult applyProfiles(MavenModel model, File basedir, MavenExplicitProfiles explicitProfiles, Collection<String> alwaysOnProfiles) throws RemoteException {
        Model nativeModel = MavenModelConverter.toNativeModel(model);

        Collection<String> enabledProfiles = explicitProfiles.getEnabledProfiles();
        Collection<String> disabledProfiles = explicitProfiles.getDisabledProfiles();
        List<Profile> activatedPom = new ArrayList<Profile>();
        List<Profile> activatedExternal = new ArrayList<Profile>();
        List<Profile> activeByDefault = new ArrayList<Profile>();

        List<Profile> rawProfiles = nativeModel.getProfiles();
        List<Profile> expandedProfilesCache = null;
        List<Profile> deactivatedProfiles = new ArrayList<Profile>();

        for (int i = 0; i < rawProfiles.size(); i++) {
            Profile eachRawProfile = rawProfiles.get(i);

            if (disabledProfiles.contains(eachRawProfile.getId())) {
                deactivatedProfiles.add(eachRawProfile);
                continue;
            }

            boolean shouldAdd = enabledProfiles.contains(eachRawProfile.getId()) || alwaysOnProfiles.contains(eachRawProfile.getId());

            Activation activation = eachRawProfile.getActivation();
            if (activation != null) {
                if (activation.isActiveByDefault()) {
                    activeByDefault.add(eachRawProfile);
                }

                // expand only if necessary
                if (expandedProfilesCache == null) {
                    expandedProfilesCache = doInterpolate(nativeModel, basedir).getProfiles();
                }
                Profile eachExpandedProfile = expandedProfilesCache.get(i);

                for (ProfileActivator eachActivator : getProfileActivators(basedir)) {
                    try {
                        if (eachActivator.canDetermineActivation(eachExpandedProfile) && eachActivator.isActive(eachExpandedProfile)) {
                            shouldAdd = true;
                            break;
                        }
                    }
                    catch (ProfileActivationException e) {
                        Maven3ServerGlobals.getLogger().warn(e);
                    }
                }
            }

            if (shouldAdd) {
                if (MavenConstants.PROFILE_FROM_POM.equals(eachRawProfile.getSource())) {
                    activatedPom.add(eachRawProfile);
                }
                else {
                    activatedExternal.add(eachRawProfile);
                }
            }
        }

        List<Profile> activatedProfiles = new ArrayList<Profile>(activatedPom.isEmpty() ? activeByDefault : activatedPom);
        activatedProfiles.addAll(activatedExternal);

        for (Profile each : activatedProfiles) {
            new DefaultProfileInjector().injectProfile(nativeModel, each, null, null);
        }

        return new ProfileApplicationResult(MavenModelConverter.convertModel(nativeModel, null), new MavenExplicitProfiles(collectProfilesIds(activatedProfiles),
            collectProfilesIds(deactivatedProfiles)));
    }

    private static Model doInterpolate(Model result, File basedir) throws RemoteException {
        try {
            AbstractStringBasedModelInterpolator interpolator = new CustomMaven3ModelInterpolator(new DefaultPathTranslator());
            interpolator.initialize();

            Properties props = MavenServerUtil.collectSystemProperties();
            ProjectBuilderConfiguration config = new DefaultProjectBuilderConfiguration().setExecutionProperties(props);
            config.setBuildStartTime(new Date());

            result = interpolator.interpolate(result, basedir, config, false);
        }
        catch (ModelInterpolationException e) {
            Maven3ServerGlobals.getLogger().warn(e);
        }
        catch (InitializationException e) {
            Maven3ServerGlobals.getLogger().error(e);
        }
        return result;
    }

    private static Collection<String> collectProfilesIds(List<Profile> profiles) {
        Collection<String> result = new HashSet<String>();
        for (Profile each : profiles) {
            if (each.getId() != null) {
                result.add(each.getId());
            }
        }
        return result;
    }

    private static ProfileActivator[] getProfileActivators(File basedir) throws RemoteException {
        SystemPropertyProfileActivator sysPropertyActivator = new SystemPropertyProfileActivator();
        DefaultContext context = new DefaultContext();
        context.put("SystemProperties", MavenServerUtil.collectSystemProperties());
        try {
            sysPropertyActivator.contextualize(context);
        }
        catch (ContextException e) {
            Maven3ServerGlobals.getLogger().error(e);
            return new ProfileActivator[0];
        }

        return new ProfileActivator[]{
            new MyFileProfileActivator(basedir),
            sysPropertyActivator,
            new JdkPrefixProfileActivator(),
            new OperatingSystemProfileActivator()
        };
    }

    @Override
    @SuppressWarnings({"unchecked"})
    public <T> T getComponent(Class<T> clazz, String roleHint) {
        try {
            return (T) myContainer.lookup(clazz.getName(), roleHint);
        }
        catch (ComponentLookupException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    @SuppressWarnings({"unchecked"})
    public <T> T getComponent(Class<T> clazz) {
        try {
            return (T) myContainer.lookup(clazz.getName());
        }
        catch (ComponentLookupException e) {
            throw new RuntimeException(e);
        }
    }

    private ArtifactRepository createLocalRepository() {
        try {
            final ArtifactRepository localRepository = getComponent(RepositorySystem.class).createLocalRepository(new File(myMavenSettings.getLocalRepository()));
            final String customRepoId = System.getProperty("maven3.localRepository.id", "localIntelliJ");
            if (customRepoId != null) {
                // see details at https://youtrack.jetbrains.com/issue/IDEA-121292
                localRepository.setId(customRepoId);
            }
            return localRepository;
        }
        catch (InvalidRepositoryException e) {
            throw new RuntimeException(e);
            // Legacy code.
        }
        //ArtifactRepositoryLayout layout = getComponent(ArtifactRepositoryLayout.class, "default");
        //ArtifactRepositoryFactory factory = getComponent(ArtifactRepositoryFactory.class);
        //
        //String url = myMavenSettings.getLocalRepository();
        //if (!url.startsWith("file:")) url = "file://" + url;
        //
        //ArtifactRepository localRepository = factory.createArtifactRepository("local", url, layout, null, null);
        //
        //boolean snapshotPolicySet = myMavenSettings.isOffline();
        //if (!snapshotPolicySet && snapshotUpdatePolicy == MavenServerSettings.UpdatePolicy.ALWAYS_UPDATE) {
        //  factory.setGlobalUpdatePolicy(ArtifactRepositoryPolicy.UPDATE_POLICY_ALWAYS);
        //}
        //factory.setGlobalChecksumPolicy(ArtifactRepositoryPolicy.CHECKSUM_POLICY_WARN);
        //
        //return localRepository;
    }

    @Override
    public void customize(@Nullable MavenWorkspaceMap workspaceMap,
                          boolean failOnUnresolvedDependency,
                          @Nonnull MavenServerConsole console,
                          @Nonnull MavenServerProgressIndicator indicator,
                          boolean alwaysUpdateSnapshots) throws RemoteException {

        try {
            customizeComponents();

            ((CustomMaven3ArtifactFactory) getComponent(ArtifactFactory.class)).customize();
            ((CustomMaven32ArtifactResolver) getComponent(ArtifactResolver.class)).customize(workspaceMap, failOnUnresolvedDependency);
            ((CustomMaven3RepositoryMetadataManager) getComponent(RepositoryMetadataManager.class)).customize(workspaceMap);
            //((CustomMaven3WagonManager)getComponent(WagonManager.class)).customize(failOnUnresolvedDependency);

            myWorkspaceMap = workspaceMap;

            myBuildStartTime = new Date();

            myAlwaysUpdateSnapshots = myAlwaysUpdateSnapshots || alwaysUpdateSnapshots;

            setConsoleAndIndicator(console, new MavenServerProgressIndicatorWrapper(indicator));
        }
        catch (Exception e) {
            throw rethrowException(e);
        }
    }

    @Override
    public void customizeComponents() throws RemoteException {
        // replace some plexus components
        myContainer.addComponent(getComponent(ArtifactFactory.class, "ide"), ArtifactFactory.ROLE);
        myContainer.addComponent(getComponent(ArtifactResolver.class, "ide"), ArtifactResolver.ROLE);
        myContainer.addComponent(getComponent(RepositoryMetadataManager.class, "ide"), RepositoryMetadataManager.class.getName());
        myContainer.addComponent(getComponent(PluginDescriptorCache.class, "ide"), PluginDescriptorCache.class.getName());

        createAndPutInterpolator(myContainer);
    }

    private ModelInterpolator createAndPutInterpolator(DefaultPlexusContainer container) {
        if (MavenStringUtil.compareVersionNumbers(getMavenVersion(), "3.6.2") >= 0) {
            org.apache.maven.model.path.DefaultPathTranslator pathTranslator = new org.apache.maven.model.path.DefaultPathTranslator();
            UrlNormalizer urlNormalizer = new DefaultUrlNormalizer();
            container.addComponent(pathTranslator, org.apache.maven.model.path.PathTranslator.class.getName());
            container.addComponent(pathTranslator, org.apache.maven.model.path.PathTranslator.class, "ide");

            container.addComponent(urlNormalizer, UrlNormalizer.class.getName());
            container.addComponent(urlNormalizer, UrlNormalizer.class, "ide");

            StringSearchModelInterpolator interpolator = new CustomMaven3ModelInterpolator2();
            interpolator.setPathTranslator(pathTranslator);
            interpolator.setUrlNormalizer(urlNormalizer);
            return interpolator;
        }
        else {

            ModelInterpolator modelInterpolator = getComponent(ModelInterpolator.class, "ide");
            myContainer.addComponent(modelInterpolator, ModelInterpolator.class.getName());
            myContainer.addComponent(getComponent(org.apache.maven.project.interpolation.ModelInterpolator.class, "ide"), org.apache.maven.project.interpolation.ModelInterpolator.ROLE);
            return modelInterpolator;
        }
    }

    private void setConsoleAndIndicator(MavenServerConsole console, MavenServerProgressIndicator indicator) {
        myConsoleWrapper.setWrappee(console);
        myCurrentIndicator = indicator;
    }

    @Nonnull
    @Override
    public MavenServerExecutionResult resolveProject(@Nonnull File file,
                                                     @Nonnull Collection<String> activeProfiles,
                                                     @Nonnull Collection<String> inactiveProfiles) throws RemoteException, MavenServerProcessCanceledException {
        DependencyTreeResolutionListener listener = new DependencyTreeResolutionListener(myConsoleWrapper);

        MavenExecutionResult result = doResolveProject(file, new ArrayList<String>(activeProfiles), new ArrayList<String>(inactiveProfiles), Arrays.<ResolutionListener>asList(listener));
        return createExecutionResult(file, result, listener.getRootNode());
    }

    @Nullable
    @Override
    public String evaluateEffectivePom(@Nonnull File file, @Nonnull List<String> activeProfiles, @Nonnull List<String> inactiveProfiles) throws RemoteException, MavenServerProcessCanceledException {
        return MavenEffectivePomDumper.evaluateEffectivePom(this, file, activeProfiles, inactiveProfiles);
    }

    @Override
    public void executeWithMavenSession(MavenExecutionRequest request, Runnable runnable) {
        DefaultMaven maven = (DefaultMaven) getComponent(Maven.class);
        SessionScope sessionScope = getComponent(SessionScope.class);
        sessionScope.enter();

        try {
            MavenSession mavenSession = createMavenSession(request, maven);
            sessionScope.seed(MavenSession.class, mavenSession);
            LegacySupport legacySupport = getComponent(LegacySupport.class);
            MavenSession oldSession = legacySupport.getSession();
            legacySupport.setSession(mavenSession);

            notifyAfterSessionStart(mavenSession);
            // adapted from {@link DefaultMaven#doExecute(MavenExecutionRequest)}
            try {
                runnable.run();
            }
            finally {
                legacySupport.setSession(oldSession);
            }
        }
        finally {
            sessionScope.exit();
        }
    }

    @Nonnull
    private MavenSession createMavenSession(MavenExecutionRequest request, DefaultMaven maven) {
        RepositorySystemSession repositorySession = maven.newRepositorySession(request);
        request.getProjectBuildingRequest().setRepositorySession(repositorySession);
        return new MavenSession(myContainer, repositorySession, request, new DefaultMavenExecutionResult());
    }

    @Nonnull
    public MavenExecutionResult doResolveProject(@Nonnull final File file,
                                                 @Nonnull final List<String> activeProfiles,
                                                 @Nonnull final List<String> inactiveProfiles,
                                                 final List<ResolutionListener> listeners) throws RemoteException {
        final MavenExecutionRequest request = createRequest(file, activeProfiles, inactiveProfiles, Collections.<String>emptyList());

        request.setUpdateSnapshots(myAlwaysUpdateSnapshots);

        final AtomicReference<MavenExecutionResult> ref = new AtomicReference<MavenExecutionResult>();

        executeWithMavenSession(request, new Runnable() {
            @Override
            public void run() {
                try {
                    // copied from DefaultMavenProjectBuilder.buildWithDependencies
                    ProjectBuilder builder = getComponent(ProjectBuilder.class);

                    CustomMaven3ModelInterpolator2 modelInterpolator = (CustomMaven3ModelInterpolator2) getComponent(ModelInterpolator.class);

                    String savedLocalRepository = modelInterpolator.getLocalRepository();
                    modelInterpolator.setLocalRepository(request.getLocalRepositoryPath().getAbsolutePath());
                    List<ProjectBuildingResult> results;

                    try {
                        // Don't use build(File projectFile, ProjectBuildingRequest request) , because it don't use cache !!!!!!!! (see http://devnet.jetbrains.com/message/5500218)
                        results = builder.build(Collections.singletonList(new File(file.getPath())), false, request.getProjectBuildingRequest());
                    }
                    finally {
                        modelInterpolator.setLocalRepository(savedLocalRepository);
                    }

                    ProjectBuildingResult buildingResult = results.get(0);

                    MavenProject project = buildingResult.getProject();

                    RepositorySystemSession repositorySession = getComponent(LegacySupport.class).getRepositorySession();
                    if (repositorySession instanceof DefaultRepositorySystemSession) {
                        ((DefaultRepositorySystemSession) repositorySession).setTransferListener(new TransferListenerAdapter(myCurrentIndicator));

                        if (myWorkspaceMap != null) {
                            ((DefaultRepositorySystemSession) repositorySession).setWorkspaceReader(new Maven32WorkspaceReader(myWorkspaceMap));
                        }
                    }

                    List<Exception> exceptions = new ArrayList<Exception>();
                    loadExtensions(project, exceptions);

                    //Artifact projectArtifact = project.getArtifact();
                    //Map managedVersions = project.getManagedVersionMap();
                    //ArtifactMetadataSource metadataSource = getComponent(ArtifactMetadataSource.class);
                    project.setDependencyArtifacts(project.createArtifacts(getComponent(ArtifactFactory.class), null, null));
                    //

                    if (USE_MVN2_COMPATIBLE_DEPENDENCY_RESOLVING) {
                        ArtifactResolutionRequest resolutionRequest = new ArtifactResolutionRequest();
                        resolutionRequest.setArtifactDependencies(project.getDependencyArtifacts());
                        resolutionRequest.setArtifact(project.getArtifact());
                        resolutionRequest.setManagedVersionMap(project.getManagedVersionMap());
                        resolutionRequest.setLocalRepository(myLocalRepository);
                        resolutionRequest.setRemoteRepositories(project.getRemoteArtifactRepositories());
                        resolutionRequest.setListeners(listeners);

                        resolutionRequest.setResolveRoot(false);
                        resolutionRequest.setResolveTransitively(true);

                        ArtifactResolver resolver = getComponent(ArtifactResolver.class);
                        ArtifactResolutionResult result = resolver.resolve(resolutionRequest);

                        project.setArtifacts(result.getArtifacts());
                        // end copied from DefaultMavenProjectBuilder.buildWithDependencies
                        ref.set(new MavenExecutionResult(project, exceptions));
                    }
                    else {
                        final DependencyResolutionResult dependencyResolutionResult = resolveDependencies(project, repositorySession);
                        final List<Dependency> dependencies = dependencyResolutionResult.getDependencies();

                        Set<Artifact> artifacts = new LinkedHashSet<Artifact>(dependencies.size());
                        for (Dependency dependency : dependencies) {
                            final Artifact artifact = RepositoryUtils.toArtifact(dependency.getArtifact());
                            artifact.setScope(dependency.getScope());
                            artifact.setOptional(dependency.isOptional());
                            artifacts.add(artifact);
                            resolveAsModule(artifact);
                        }

                        project.setArtifacts(artifacts);
                        ref.set(new MavenExecutionResult(project, dependencyResolutionResult, exceptions));
                    }
                }
                catch (Exception e) {
                    ref.set(handleException(e));
                }
            }
        });

        return ref.get();
    }

    private boolean resolveAsModule(Artifact a) {
        MavenWorkspaceMap map = myWorkspaceMap;
        if (map == null) {
            return false;
        }

        MavenWorkspaceMap.Data resolved = map.findFileAndOriginalId(MavenModelConverter.createMavenId(a));
        if (resolved == null) {
            return false;
        }

        a.setResolved(true);
        a.setFile(resolved.getFile(a.getType()));
        a.selectVersion(resolved.originalId.getVersion());
        return true;
    }

    /**
     * copied from {@link DefaultProjectBuilder#resolveDependencies(MavenProject, RepositorySystemSession)}
     */
    private DependencyResolutionResult resolveDependencies(MavenProject project, RepositorySystemSession session) {
        DependencyResolutionResult resolutionResult;

        try {
            ProjectDependenciesResolver dependencyResolver = getComponent(ProjectDependenciesResolver.class);
            DefaultDependencyResolutionRequest resolution = new DefaultDependencyResolutionRequest(project, session);
            resolutionResult = dependencyResolver.resolve(resolution);
        }
        catch (DependencyResolutionException e) {
            resolutionResult = e.getResult();
        }

        Set<Artifact> artifacts = new LinkedHashSet<Artifact>();
        if (resolutionResult.getDependencyGraph() != null) {
            RepositoryUtils.toArtifacts(artifacts, resolutionResult.getDependencyGraph().getChildren(), Collections.singletonList(project.getArtifact().getId()), null);

            // Maven 2.x quirk: an artifact always points at the local repo, regardless whether resolved or not
            LocalRepositoryManager lrm = session.getLocalRepositoryManager();
            for (Artifact artifact : artifacts) {
                if (!artifact.isResolved()) {
                    String path = lrm.getPathForLocalArtifact(RepositoryUtils.toArtifact(artifact));
                    artifact.setFile(new File(lrm.getRepository().getBasedir(), path));
                }
            }
        }
        project.setResolvedArtifacts(artifacts);
        project.setArtifacts(artifacts);

        return resolutionResult;
    }

    /**
     * adapted from {@link DefaultMaven#doExecute(MavenExecutionRequest)}
     */
    private void loadExtensions(MavenProject project, List<Exception> exceptions) {
        ClassLoader originalClassLoader = Thread.currentThread().getContextClassLoader();
        Collection<AbstractMavenLifecycleParticipant> lifecycleParticipants = getLifecycleParticipants(Arrays.asList(project));
        if (!lifecycleParticipants.isEmpty()) {
            LegacySupport legacySupport = getComponent(LegacySupport.class);
            MavenSession session = legacySupport.getSession();
            session.setCurrentProject(project);
            session.setProjects(Arrays.asList(project));

            for (AbstractMavenLifecycleParticipant listener : lifecycleParticipants) {
                Thread.currentThread().setContextClassLoader(listener.getClass().getClassLoader());
                try {
                    listener.afterProjectsRead(session);
                }
                catch (MavenExecutionException e) {
                    exceptions.add(e);
                }
                finally {
                    Thread.currentThread().setContextClassLoader(originalClassLoader);
                }
            }
        }
    }

    /**
     * adapted from {@link DefaultMaven#getLifecycleParticipants(Collection)}
     */
    @Override
    public Collection<AbstractMavenLifecycleParticipant> getLifecycleParticipants(Collection<MavenProject> projects) {
        Collection<AbstractMavenLifecycleParticipant> lifecycleListeners = new LinkedHashSet<AbstractMavenLifecycleParticipant>();

        ClassLoader originalClassLoader = Thread.currentThread().getContextClassLoader();
        try {
            try {
                lifecycleListeners.addAll(myContainer.lookupList(AbstractMavenLifecycleParticipant.class));
            }
            catch (ComponentLookupException e) {
                // this is just silly, lookupList should return an empty list!
                warn("Failed to lookup lifecycle participants", e);
            }

            Collection<ClassLoader> scannedRealms = new HashSet<ClassLoader>();

            for (MavenProject project : projects) {
                ClassLoader projectRealm = project.getClassRealm();

                if (projectRealm != null && scannedRealms.add(projectRealm)) {
                    Thread.currentThread().setContextClassLoader(projectRealm);

                    try {
                        lifecycleListeners.addAll(myContainer.lookupList(AbstractMavenLifecycleParticipant.class));
                    }
                    catch (ComponentLookupException e) {
                        // this is just silly, lookupList should return an empty list!
                        warn("Failed to lookup lifecycle participants", e);
                    }
                }
            }
        }
        finally {
            Thread.currentThread().setContextClassLoader(originalClassLoader);
        }

        return lifecycleListeners;
    }

    @Override
    public MavenExecutionRequest createRequest(File file, List<String> activeProfiles, List<String> inactiveProfiles, List<String> goals) throws RemoteException {
        //Properties executionProperties = myMavenSettings.getProperties();
        //if (executionProperties == null) {
        //  executionProperties = new Properties();
        //}

        MavenExecutionRequest result = new DefaultMavenExecutionRequest();

        try {
            getComponent(MavenExecutionRequestPopulator.class).populateFromSettings(result, myMavenSettings);

            result.setGoals(goals);

            result.setPom(file);

            getComponent(MavenExecutionRequestPopulator.class).populateDefaults(result);

            result.setSystemProperties(mySystemProperties);

            result.setActiveProfiles(activeProfiles);
            result.setInactiveProfiles(inactiveProfiles);

            result.setStartTime(myBuildStartTime);

            final Method setMultiModuleProjectDirectoryMethod = getSetMultiModuleProjectDirectoryMethod(result);
            if (setMultiModuleProjectDirectoryMethod != null) {
                try {
                    if (file == null) {
                        file = new File(MavenFileUtil.getTempDirectory());
                    }
                    setMultiModuleProjectDirectoryMethod.invoke(result, MavenServerUtil.findMavenBasedir(file));
                }
                catch (Exception e) {
                    Maven3ServerGlobals.getLogger().error(e);
                }
            }

            if (result.getExecutionListener() == null) {
                result.setExecutionListener(new AbstractExecutionListener());
            }

            return result;
        }
        catch (MavenExecutionRequestPopulationException e) {
            throw new RuntimeException(e);
        }
    }

    private static Method getSetMultiModuleProjectDirectoryMethod(MavenExecutionRequest result) {
        try {
            Method method = result.getClass().getDeclaredMethod("setMultiModuleProjectDirectory", File.class);
            method.setAccessible(true);
            return method;
        }
        catch (NoSuchMethodException e) {
            return null;
        }
        catch (SecurityException e) {
            return null;
        }
    }

    @Nonnull
    public File getLocalRepositoryFile() {
        return new File(myLocalRepository.getBasedir());
    }

    @Nonnull
    private MavenServerExecutionResult createExecutionResult(File file, MavenExecutionResult result, DependencyNode rootNode) throws RemoteException {
        Collection<MavenProjectProblem> problems = new ArrayList<MavenProjectProblem>();
        Set<MavenId> unresolvedArtifacts = new HashSet<MavenId>();

        validate(file, result.getExceptions(), problems, unresolvedArtifacts);

        MavenProject mavenProject = result.getMavenProject();
        if (mavenProject == null) {
            return new MavenServerExecutionResult(null, problems, unresolvedArtifacts);
        }

        MavenModel model = null;
        try {
            if (USE_MVN2_COMPATIBLE_DEPENDENCY_RESOLVING) {
                //noinspection unchecked
                final List<DependencyNode> dependencyNodes = rootNode == null ? Collections.<DependencyNode>emptyList() : rootNode.getChildren();
                model = MavenModelConverter.convertModel(mavenProject.getModel(), mavenProject.getCompileSourceRoots(), mavenProject.getTestCompileSourceRoots(), mavenProject.getArtifacts(),
                    dependencyNodes, mavenProject.getExtensionArtifacts(), getLocalRepositoryFile());
            }
            else {
                final DependencyResolutionResult dependencyResolutionResult = result.getDependencyResolutionResult();
                final org.eclipse.aether.graph.DependencyNode dependencyGraph = dependencyResolutionResult != null ? dependencyResolutionResult.getDependencyGraph() : null;

                final List<org.eclipse.aether.graph.DependencyNode> dependencyNodes = dependencyGraph != null ? dependencyGraph.getChildren() : Collections.<org.eclipse.aether.graph
                    .DependencyNode>emptyList();
                model = Maven3AetherModelConverter.convertModelWithAetherDependencyTree(mavenProject.getModel(), mavenProject.getCompileSourceRoots(), mavenProject.getTestCompileSourceRoots(),
                    mavenProject.getArtifacts(), dependencyNodes, mavenProject.getExtensionArtifacts(), getLocalRepositoryFile());
            }
        }
        catch (Exception e) {
            validate(mavenProject.getFile(), Collections.singleton(e), problems, null);
        }

        RemoteNativeMavenProjectHolder holder = new RemoteNativeMavenProjectHolder(mavenProject);
        try {
            UnicastRemoteObject.exportObject(holder, 0);
        }
        catch (RemoteException e) {
            throw new RuntimeException(e);
        }

        Collection<String> activatedProfiles = collectActivatedProfiles(mavenProject);

        MavenServerExecutionResult.ProjectData data = new MavenServerExecutionResult.ProjectData(model, MavenModelConverter.convertToMap(mavenProject.getModel()), holder, activatedProfiles);
        return new MavenServerExecutionResult(data, problems, unresolvedArtifacts);
    }

    private void validate(@Nonnull File file,
                          @Nonnull Collection<Exception> exceptions,
                          @Nonnull Collection<MavenProjectProblem> problems,
                          @Nullable Collection<MavenId> unresolvedArtifacts) throws RemoteException {
        for (Throwable each : exceptions) {
            Maven3ServerGlobals.getLogger().info(each);

            if (each instanceof IllegalStateException && each.getCause() != null) {
                each = each.getCause();
            }

            if (each instanceof InvalidProjectModelException) {
                ModelValidationResult modelValidationResult = ((InvalidProjectModelException) each).getValidationResult();
                if (modelValidationResult != null) {
                    for (Object eachValidationProblem : modelValidationResult.getMessages()) {
                        problems.add(MavenProjectProblem.createStructureProblem(file.getPath(), (String) eachValidationProblem));
                    }
                }
                else {
                    problems.add(MavenProjectProblem.createStructureProblem(file.getPath(), each.getCause().getMessage()));
                }
            }
            else if (each instanceof ProjectBuildingException) {
                String causeMessage = each.getCause() != null ? each.getCause().getMessage() : each.getMessage();
                problems.add(MavenProjectProblem.createStructureProblem(file.getPath(), causeMessage));
            }
            else {
                problems.add(MavenProjectProblem.createStructureProblem(file.getPath(), each.getMessage()));
            }
        }
        if (unresolvedArtifacts != null) {
            unresolvedArtifacts.addAll(retrieveUnresolvedArtifactIds());
        }
    }

    private Set<MavenId> retrieveUnresolvedArtifactIds() {
        Set<MavenId> result = new HashSet<MavenId>();
        // TODO collect unresolved artifacts
        //((CustomMaven3WagonManager)getComponent(WagonManager.class)).getUnresolvedCollector().retrieveUnresolvedIds(result);
        //((CustomMaven3ArtifactResolver)getComponent(ArtifactResolver.class)).getUnresolvedCollector().retrieveUnresolvedIds(result);
        return result;
    }

    @Nonnull
    @Override
    public MavenArtifact resolve(@Nonnull MavenArtifactInfo info, @Nonnull List<MavenRemoteRepository> remoteRepositories) throws RemoteException, MavenServerProcessCanceledException {
        return doResolve(info, remoteRepositories);
    }

    @Nonnull
    @Override
    public List<MavenArtifact> resolveTransitively(@Nonnull List<MavenArtifactInfo> artifacts,
                                                   @Nonnull List<MavenRemoteRepository> remoteRepositories) throws RemoteException, MavenServerProcessCanceledException {
        try {
            final List<RemoteRepository> repositories = RepositoryUtils.toRepos(convertRepositories(remoteRepositories));
            final List<Dependency> dependencies = convertToDependencies(artifacts);

            // resolved with the repository system inside a Maven session, like IntelliJ's resolveProcessorPathEntries:
            // the legacy ArtifactResolver needs the repository session of the current Maven session in Maven 3.9+
            MavenExecutionRequest request = createRequest(null, Collections.<String>emptyList(), Collections.<String>emptyList(), Collections.<String>emptyList());
            final AtomicReference<DependencyResult> result = new AtomicReference<DependencyResult>();
            final AtomicReference<Exception> failure = new AtomicReference<Exception>();
            executeWithMavenSession(request, new Runnable() {
                @Override
                public void run() {
                    try {
                        DependencyRequest dependencyRequest = new DependencyRequest();
                        dependencyRequest.setCollectRequest(new CollectRequest(dependencies, Collections.<Dependency>emptyList(), repositories));
                        RepositorySystemSession repositorySession = getComponent(LegacySupport.class).getSession().getRepositorySession();
                        result.set(getComponent(org.eclipse.aether.RepositorySystem.class).resolveDependencies(repositorySession, dependencyRequest));
                    }
                    catch (Exception e) {
                        failure.set(e);
                    }
                }
            });
            if (failure.get() instanceof org.eclipse.aether.resolution.DependencyResolutionException) {
                Maven3ServerGlobals.getLogger().info(failure.get());
                return Collections.emptyList();
            }
            if (failure.get() != null) {
                throw failure.get();
            }

            List<MavenArtifact> resolved = new ArrayList<MavenArtifact>();
            for (ArtifactResult artifactResult : result.get().getArtifactResults()) {
                org.eclipse.aether.artifact.Artifact artifact = artifactResult.getArtifact();
                if (artifact == null) {
                    for (Exception e : artifactResult.getExceptions()) {
                        Maven3ServerGlobals.getLogger().info(e);
                    }
                    continue;
                }
                resolved.add(new MavenArtifact(
                    artifact.getGroupId(),
                    artifact.getArtifactId(),
                    artifact.getVersion(),
                    artifact.getBaseVersion(),
                    artifact.getExtension(),
                    artifact.getClassifier(),
                    artifactResult.getRequest().getDependencyNode().getDependency().getScope(),
                    false,
                    artifact.getExtension(),
                    artifact.getFile(),
                    getLocalRepositoryFile(),
                    artifactResult.isResolved(),
                    false
                ));
            }
            return resolved;
        }
        catch (Exception e) {
            throw rethrowException(e);
        }
    }

    private List<Dependency> convertToDependencies(Collection<MavenArtifactInfo> artifacts) {
        ArtifactHandlerManager artifactHandlerManager = getComponent(ArtifactHandlerManager.class);
        List<Dependency> dependencies = new ArrayList<Dependency>();
        for (MavenArtifactInfo each : artifacts) {
            ArtifactHandler handler = artifactHandlerManager.getArtifactHandler(each.getPackaging());
            org.eclipse.aether.artifact.Artifact artifact = new org.eclipse.aether.artifact.DefaultArtifact(
                each.getGroupId(),
                each.getArtifactId(),
                each.getClassifier(),
                handler.getExtension(),
                each.getVersion());
            dependencies.add(new Dependency(artifact, JavaScopes.RUNTIME, false, new HashSet<Exclusion>()));
        }
        return dependencies;
    }

    @Override
    public Collection<MavenArtifact> resolvePlugin(@Nonnull final MavenPlugin plugin,
                                                   @Nonnull final List<MavenRemoteRepository> repositories,
                                                   int nativeMavenProjectId,
                                                   final boolean transitive) throws RemoteException, MavenServerProcessCanceledException {
        try {
            Plugin mavenPlugin = new Plugin();
            mavenPlugin.setGroupId(plugin.getGroupId());
            mavenPlugin.setArtifactId(plugin.getArtifactId());
            mavenPlugin.setVersion(plugin.getVersion());
            MavenProject project = RemoteNativeMavenProjectHolder.findProjectById(nativeMavenProjectId);

            Plugin pluginFromProject = project.getBuild().getPluginsAsMap().get(plugin.getGroupId() + ':' + plugin.getArtifactId());
            if (pluginFromProject != null) {
                mavenPlugin.setDependencies(pluginFromProject.getDependencies());
            }

            final MavenExecutionRequest request = createRequest(null, Collections.<String>emptyList(), Collections.<String>emptyList(), Collections.<String>emptyList());

            DefaultMaven maven = (DefaultMaven) getComponent(Maven.class);
            RepositorySystemSession repositorySystemSession = maven.newRepositorySession(request);

            PluginDependenciesResolver pluginDependenciesResolver = getComponent(PluginDependenciesResolver.class);

            org.eclipse.aether.artifact.Artifact pluginArtifact = pluginDependenciesResolver.resolve(mavenPlugin, project.getRemotePluginRepositories(), repositorySystemSession);

            org.eclipse.aether.graph.DependencyNode node = pluginDependenciesResolver.resolve(mavenPlugin, pluginArtifact, null, project.getRemotePluginRepositories(), repositorySystemSession);

            PreorderNodeListGenerator nlg = new PreorderNodeListGenerator();
            node.accept(nlg);

            List<MavenArtifact> res = new ArrayList<MavenArtifact>();

            for (org.eclipse.aether.artifact.Artifact artifact : nlg.getArtifacts(true)) {
                if (!MavenStringUtil.equal(artifact.getArtifactId(), plugin.getArtifactId()) || !MavenStringUtil.equal(artifact.getGroupId(), plugin.getGroupId())) {
                    res.add(MavenModelConverter.convertArtifact(RepositoryUtils.toArtifact(artifact), getLocalRepositoryFile()));
                }
            }

            return res;
        }
        catch (Exception e) {
            Maven3ServerGlobals.getLogger().info(e);
            return Collections.emptyList();
        }
    }

    private MavenArtifact doResolve(MavenArtifactInfo info, List<MavenRemoteRepository> remoteRepositories) throws RemoteException {
        Artifact resolved = doResolve(createArtifact(info), convertRepositories(remoteRepositories));
        return MavenModelConverter.convertArtifact(resolved, getLocalRepositoryFile());
    }

    private Artifact doResolve(Artifact artifact, List<ArtifactRepository> remoteRepositories) throws RemoteException {
        try {
            return resolve(artifact, remoteRepositories);
        }
        catch (Exception e) {
            Maven3ServerGlobals.getLogger().info(e);
        }
        return artifact;
    }

    private Artifact resolve(@Nonnull final Artifact artifact,
                             @Nonnull final List<ArtifactRepository> repos) throws ArtifactResolutionException, ArtifactNotFoundException, RemoteException, org.eclipse.aether.resolution
        .ArtifactResolutionException {

        final String mavenVersion = getMavenVersion();
        // org.eclipse.aether.RepositorySystem.newResolutionRepositories() method doesn't exist in aether-api-0.9.0.M2.jar used before maven 3.2.5
        // see https://youtrack.jetbrains.com/issue/IDEA-140208 for details
        if (USE_MVN2_COMPATIBLE_DEPENDENCY_RESOLVING || MavenStringUtil.compareVersionNumbers(mavenVersion, "3.2.5") < 0) {
            MavenExecutionRequest request = new DefaultMavenExecutionRequest();
            request.setRemoteRepositories(repos);
            try {
                getComponent(MavenExecutionRequestPopulator.class).populateFromSettings(request, myMavenSettings);
                getComponent(MavenExecutionRequestPopulator.class).populateDefaults(request);
            }
            catch (MavenExecutionRequestPopulationException e) {
                throw new RuntimeException(e);
            }

            getComponent(ArtifactResolver.class).resolve(artifact, request.getRemoteRepositories(), myLocalRepository);
            return artifact;
        }
        else {
            final MavenExecutionRequest request = createRequest(null, Collections.<String>emptyList(), Collections.<String>emptyList(), Collections.<String>emptyList());
            for (ArtifactRepository artifactRepository : repos) {
                request.addRemoteRepository(artifactRepository);
            }

            DefaultMaven maven = (DefaultMaven) getComponent(Maven.class);
            RepositorySystemSession repositorySystemSession = maven.newRepositorySession(request);

            initalizeLogger();

            final org.eclipse.aether.RepositorySystem repositorySystem = getComponent(org.eclipse.aether.RepositorySystem.class);
            List<RemoteRepository> repositories = RepositoryUtils.toRepos(request.getRemoteRepositories());
            repositories = repositorySystem.newResolutionRepositories(repositorySystemSession, repositories);

            final ArtifactResult artifactResult = repositorySystem.resolveArtifact(repositorySystemSession, new ArtifactRequest(RepositoryUtils.toArtifact(artifact), repositories, null));

            return RepositoryUtils.toArtifact(artifactResult.getArtifact());
        }
    }

    protected void initalizeLogger() {
        final org.eclipse.aether.impl.ArtifactResolver artifactResolver = getComponent(org.eclipse.aether.impl.ArtifactResolver.class);
        final Maven3WrapperAetherLoggerFactory loggerFactory = new Maven3WrapperAetherLoggerFactory(myConsoleWrapper);
        if (artifactResolver instanceof DefaultArtifactResolver) {
            ((DefaultArtifactResolver) artifactResolver).setLoggerFactory(loggerFactory);
        }

        final org.eclipse.aether.RepositorySystem repositorySystem = getComponent(org.eclipse.aether.RepositorySystem.class);
        if (repositorySystem instanceof DefaultRepositorySystem) {
            ((DefaultRepositorySystem) repositorySystem).setLoggerFactory(loggerFactory);
        }
    }

    @Nonnull
    @Override
    protected List<ArtifactRepository> convertRepositories(List<MavenRemoteRepository> repositories) throws RemoteException {
        List<ArtifactRepository> result = new ArrayList<ArtifactRepository>();
        for (MavenRemoteRepository each : repositories) {
            try {
                ArtifactRepositoryFactory factory = getComponent(ArtifactRepositoryFactory.class);
                result.add(ProjectUtils.buildArtifactRepository(MavenModelConverter.toNativeRepository(each), factory, myContainer));
            }
            catch (InvalidRepositoryException e) {
                Maven3ServerGlobals.getLogger().warn(e);
            }
        }
        return result;
    }

    private Artifact createArtifact(MavenArtifactInfo info) {
        return getComponent(ArtifactFactory.class).createArtifactWithClassifier(info.getGroupId(), info.getArtifactId(), info.getVersion(), info.getPackaging(), info.getClassifier());
    }

    @Nonnull
    @Override
    public MavenServerExecutionResult execute(@Nonnull File file,
                                              @Nonnull Collection<String> activeProfiles,
                                              @Nonnull Collection<String> inactiveProfiles,
                                              @Nonnull List<String> goals,
                                              @Nonnull List<String> selectedProjects,
                                              boolean alsoMake,
                                              boolean alsoMakeDependents) throws RemoteException, MavenServerProcessCanceledException {
        MavenExecutionResult result = doExecute(file, new ArrayList<String>(activeProfiles), new ArrayList<String>(inactiveProfiles), goals, selectedProjects, alsoMake, alsoMakeDependents);

        return createExecutionResult(file, result, null);
    }

    private MavenExecutionResult doExecute(@Nonnull final File file,
                                           @Nonnull final List<String> activeProfiles,
                                           @Nonnull final List<String> inactiveProfiles,
                                           @Nonnull final List<String> goals,
                                           @Nonnull final List<String> selectedProjects,
                                           boolean alsoMake,
                                           boolean alsoMakeDependents) throws RemoteException {
        final MavenExecutionRequest request = createRequest(file, activeProfiles, inactiveProfiles, goals);

        if (!selectedProjects.isEmpty()) {
            request.setRecursive(true);
            request.setSelectedProjects(selectedProjects);
            if (alsoMake && alsoMakeDependents) {
                request.setMakeBehavior(ReactorManager.MAKE_BOTH_MODE);
            }
            else if (alsoMake) {
                request.setMakeBehavior(ReactorManager.MAKE_MODE);
            }
            else if (alsoMakeDependents) {
                request.setMakeBehavior(ReactorManager.MAKE_DEPENDENTS_MODE);
            }
        }

        final org.apache.maven.execution.MavenExecutionResult[] resultRef = new org.apache.maven.execution.MavenExecutionResult[1];
        executeWithMavenSession(request, new Runnable() {
            @Override
            public void run() {
                try {
                    resultRef[0] = safeExecute(request, getComponent(Maven.class));
                }
                catch (RemoteException e) {
                    throw new RuntimeException(e);
                }
            }
        });

        org.apache.maven.execution.MavenExecutionResult executionResult = resultRef[0];
        return new MavenExecutionResult(executionResult.getProject(), filterExceptions(executionResult.getExceptions()));
    }

    private org.apache.maven.execution.MavenExecutionResult safeExecute(MavenExecutionRequest request, Maven maven) throws RemoteException {
        MavenLeakDetector detector = new MavenLeakDetector().mark();
        org.apache.maven.execution.MavenExecutionResult result = maven.execute(request);
        detector.check();
        return result;
    }

    @Override
    public void reset() throws RemoteException {
        try {
            setConsoleAndIndicator(null, null);

            final ArtifactFactory artifactFactory = getComponent(ArtifactFactory.class);
            if (artifactFactory instanceof CustomMaven3ArtifactFactory) {
                ((CustomMaven3ArtifactFactory) artifactFactory).reset();
            }
            final ArtifactResolver artifactResolver = getComponent(ArtifactResolver.class);
            if (artifactResolver instanceof CustomMaven32ArtifactResolver) {
                ((CustomMaven32ArtifactResolver) artifactResolver).reset();
            }
            final RepositoryMetadataManager repositoryMetadataManager = getComponent(RepositoryMetadataManager.class);
            if (repositoryMetadataManager instanceof CustomMaven3RepositoryMetadataManager) {
                ((CustomMaven3RepositoryMetadataManager) repositoryMetadataManager).reset();
            }
            //((CustomWagonManager)getComponent(WagonManager.class)).reset();
        }
        catch (Exception e) {
            throw rethrowException(e);
        }
    }

    @Override
    public void release() throws RemoteException {
        myContainer.dispose();
    }

    @Override
    public void clearCaches() throws RemoteException {
        // do nothing
    }

    @Override
    public void clearCachesFor(MavenId projectId) throws RemoteException {
        // do nothing
    }

    @Override
    protected ArtifactRepository getLocalRepository() {
        return myLocalRepository;
    }
}
