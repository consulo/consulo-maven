/*
 * Copyright 2000-2010 JetBrains s.r.o.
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
package org.jetbrains.idea.maven.utils.library;

import consulo.application.Application;
import consulo.application.WriteAction;
import consulo.application.progress.ProgressIndicator;
import consulo.application.progress.ProgressManager;
import consulo.application.progress.Task;
import consulo.content.base.BinariesOrderRootType;
import consulo.content.base.DocumentationOrderRootType;
import consulo.content.base.SourcesOrderRootType;
import consulo.content.library.NewLibraryConfiguration;
import consulo.content.library.OrderRoot;
import consulo.content.library.ui.LibraryEditor;
import consulo.localize.LocalizeValue;
import consulo.maven.MavenNotificationGroup;
import consulo.maven.rt.server.common.model.*;
import consulo.platform.base.localize.CommonLocalize;
import consulo.project.Project;
import consulo.project.ui.notification.NotificationService;
import consulo.ui.annotation.RequiredUIAccess;
import consulo.ui.ex.awt.DialogWrapper;
import consulo.ui.ex.awt.Messages;
import consulo.util.collection.SmartList;
import consulo.util.io.FilePermissionCopier;
import consulo.util.io.FileUtil;
import consulo.util.lang.Pair;
import consulo.util.lang.StringUtil;
import consulo.util.lang.ref.SimpleReference;
import consulo.virtualFileSystem.VirtualFile;
import consulo.virtualFileSystem.VirtualFileManager;
import consulo.virtualFileSystem.util.VirtualFileUtil;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import org.jetbrains.idea.maven.buildtool.MavenSyncConsole;
import org.jetbrains.idea.maven.importing.MavenExtraArtifactType;
import org.jetbrains.idea.maven.project.MavenEmbeddersManager;
import org.jetbrains.idea.maven.project.MavenProjectsManager;
import org.jetbrains.idea.maven.server.MavenEmbedderWrapper;
import org.jetbrains.idea.maven.services.MavenRepositoryServicesManager;
import org.jetbrains.idea.maven.utils.MavenLog;
import org.jetbrains.idea.maven.utils.MavenProcessCanceledException;
import org.jetbrains.idea.maven.utils.MavenProgressIndicator;
import org.jetbrains.idea.maven.utils.RepositoryAttachDialog;

import javax.swing.*;
import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * @author Gregory.Shrago
 */
public class RepositoryAttachHandler {
    @Nullable
    @RequiredUIAccess
    public static NewLibraryConfiguration chooseLibraryAndDownload(
        @Nonnull Project project,
        @Nullable String initialFilter,
        JComponent parentComponent
    ) {
        RepositoryAttachDialog dialog = new RepositoryAttachDialog(project, false, initialFilter);
        dialog.setTitle("Download Library From Maven Repository");
        dialog.show();
        if (dialog.getExitCode() != DialogWrapper.OK_EXIT_CODE) {
            return null;
        }

        String copyTo = dialog.getDirectoryPath();
        final String coord = dialog.getCoordinateText();
        boolean attachJavaDoc = dialog.getAttachJavaDoc();
        boolean attachSources = dialog.getAttachSources();
        SmartList<MavenExtraArtifactType> extraTypes = new SmartList<>();
        if (attachSources) {
            extraTypes.add(MavenExtraArtifactType.SOURCES);
        }
        if (attachJavaDoc) {
            extraTypes.add(MavenExtraArtifactType.DOCS);
        }
        SimpleReference<NewLibraryConfiguration> result = SimpleReference.create(null);
        resolveLibrary(
            project,
            coord,
            extraTypes,
            dialog.getRepositories(),
            artifacts -> {
                if (!artifacts.isEmpty()) {
                    WriteAction.run(() -> {
                    });
                    final List<OrderRoot> roots = createRoots(artifacts, copyTo);
                    result.set(new NewLibraryConfiguration(
                        coord,
                        RepositoryLibraryType.getInstance(),
                        new RepositoryLibraryProperties(coord)
                    ) {
                        @Override
                        public void addRoots(@Nonnull LibraryEditor editor) {
                            editor.addRoots(roots);
                        }
                    });

                    StringBuilder sb = new StringBuilder();
                    String title = "The following files were downloaded:";
                    sb.append("<ol>");
                    for (MavenArtifact each : artifacts) {
                        sb.append("<li>");
                        sb.append(each.getFile().getName());
                        String scope = each.getScope();
                        if (scope != null) {
                            sb.append(" (");
                            sb.append(scope);
                            sb.append(")");
                        }
                        sb.append("</li>");
                    }
                    sb.append("</ol>");

                    NotificationService.getInstance().newInfo(MavenNotificationGroup.REPOSITORY)
                        .title(LocalizeValue.localizeTODO(title))
                        .content(LocalizeValue.localizeTODO(sb.toString()))
                        .notify(project);
                }
            }
        );

        NewLibraryConfiguration configuration = result.get();
        if (configuration == null) {
            Messages.showErrorDialog(parentComponent, "No files were downloaded for " + coord, CommonLocalize.titleError().get());
        }
        return configuration;
    }

    private static List<OrderRoot> createRoots(Collection<MavenArtifact> artifacts, String copyTo) {
        List<OrderRoot> result = new ArrayList<>();
        VirtualFileManager manager = VirtualFileManager.getInstance();
        for (MavenArtifact each : artifacts) {
            try {
                File repoFile = each.getFile();
                File toFile = repoFile;
                if (copyTo != null) {
                    toFile = new File(copyTo, repoFile.getName());
                    if (repoFile.exists()) {
                        FileUtil.copy(repoFile, toFile, FilePermissionCopier.BY_NIO2);
                    }
                }
                // search for jar file first otherwise lib root won't be found!
                manager.refreshAndFindFileByUrl(VirtualFileUtil.pathToUrl(FileUtil.toSystemIndependentName(toFile.getPath())));
                String url = VirtualFileUtil.getUrlForLibraryRoot(toFile);
                VirtualFile file = manager.refreshAndFindFileByUrl(url);
                if (file != null) {
                    String rootType;
                    if (MavenExtraArtifactType.DOCS.getDefaultClassifier().equals(each.getClassifier())) {
                        rootType = DocumentationOrderRootType.ID;
                    }
                    else if (MavenExtraArtifactType.SOURCES.getDefaultClassifier().equals(each.getClassifier())) {
                        rootType = SourcesOrderRootType.ID;
                    }
                    else {
                        rootType = BinariesOrderRootType.ID;
                    }
                    result.add(new OrderRoot(file, rootType));
                }
            }
            catch (IOException e) {
                MavenLog.LOG.warn(e);
            }
        }
        return result;
    }

    public static void searchArtifacts(
        Project project,
        String coord,
        BiPredicate<Collection<Pair<MavenArtifactInfo, MavenRepositoryInfo>>, Boolean> resultProcessor
    ) {
        if (StringUtil.isEmpty(coord)) {
            return;
        }
        final MavenArtifactInfo template;
        if (coord.indexOf(':') == -1 && Character.isUpperCase(coord.charAt(0))) {
            template = new MavenArtifactInfo(null, null, null, "jar", null, coord, null);
        }
        else {
            template = new MavenArtifactInfo(getMavenId(coord), "jar", null);
        }
        ProgressManager.getInstance().run(new Task.Backgroundable(project, "Maven", false) {
            @Override
            public void run(@Nonnull ProgressIndicator indicator) {
                String[] urls = MavenRepositoryServicesManager.getServiceUrls();
                boolean tooManyResults = false;
                AtomicBoolean proceedFlag = new AtomicBoolean(true);

                for (int i = 0, length = urls.length; i < length; i++) {
                    if (!proceedFlag.get()) {
                        break;
                    }
                    List<Pair<MavenArtifactInfo, MavenRepositoryInfo>> resultList = new ArrayList<>();
                    try {
                        String serviceUrl = urls[i];
                        List<MavenArtifactInfo> artifacts;
                        artifacts = MavenRepositoryServicesManager.findArtifacts(template, serviceUrl);
                        if (!artifacts.isEmpty()) {
                            if (!proceedFlag.get()) {
                                break;
                            }
                            List<MavenRepositoryInfo> repositories = MavenRepositoryServicesManager.getRepositories(serviceUrl);
                            Map<String, MavenRepositoryInfo> map = new HashMap<>();
                            for (MavenRepositoryInfo repository : repositories) {
                                map.put(repository.getId(), repository);
                            }
                            for (MavenArtifactInfo artifact : artifacts) {
                                if (artifact == null) {
                                    tooManyResults = true;
                                }
                                else {
                                    resultList.add(Pair.create(artifact, map.get(artifact.getRepositoryId())));
                                }
                            }
                        }
                    }
                    catch (Exception e) {
                        MavenLog.LOG.error(e);
                    }
                    finally {
                        if (!proceedFlag.get()) {
                            break;
                        }
                        Boolean aBoolean = i == length - 1 ? tooManyResults : null;
                        Application.get().invokeLater(
                            () -> proceedFlag.set(resultProcessor.test(resultList, aBoolean)),
                            () -> !proceedFlag.get()
                        );
                    }
                }
            }
        });
    }

    public static void searchRepositories(
        final Project project,
        final Collection<String> nexusUrls,
        final Predicate<Collection<MavenRepositoryInfo>> resultProcessor
    ) {
        ProgressManager.getInstance().run(new Task.Backgroundable(project, "Maven", false) {
            @Override
            public void run(@Nonnull ProgressIndicator indicator) {
                SimpleReference<List<MavenRepositoryInfo>> result = SimpleReference.create(Collections.<MavenRepositoryInfo>emptyList());
                try {
                    List<MavenRepositoryInfo> repoList = new ArrayList<>();
                    for (String nexusUrl : nexusUrls) {
                        List<MavenRepositoryInfo> repositories;
                        try {
                            repositories = MavenRepositoryServicesManager.getRepositories(nexusUrl);
                        }
                        catch (Exception ex) {
                            MavenLog.LOG.warn("Accessing Service at: " + nexusUrl, ex);
                            continue;
                        }
                        repoList.addAll(repositories);
                    }
                    result.set(repoList);
                }
                catch (Exception e) {
                    MavenLog.LOG.error(e);
                }
                finally {
                    Application.get().invokeLater(() -> resultProcessor.test(result.get()));
                }
            }
        });
    }

    private static void resolveLibrary(
        Project project,
        String coord,
        List<MavenExtraArtifactType> extraTypes,
        Collection<MavenRepositoryInfo> repositories,
        Consumer<List<MavenArtifact>> resultProcessor
    ) {
        final MavenId mavenId = getMavenId(coord);
        Task task = new Task.Modal(project, "Maven", false) {
            @Override
            public void run(@Nonnull ProgressIndicator indicator) {
                doResolveInner(project, mavenId, extraTypes, repositories, resultProcessor, indicator);
            }
        };
        ProgressManager.getInstance().run(task);
    }

    private static void doResolveInner(
        Project project,
        MavenId mavenId,
        List<MavenExtraArtifactType> extraTypes,
        Collection<MavenRepositoryInfo> repositories,
        Consumer<List<MavenArtifact>> resultProcessor,
        ProgressIndicator indicator
    ) {
        boolean cancelled = false;
        Collection<MavenArtifact> result = new LinkedHashSet<>();
        MavenEmbeddersManager manager = MavenProjectsManager.getInstance(project).getEmbeddersManager();
        MavenEmbedderWrapper embedder = manager.getEmbedder(MavenEmbeddersManager.FOR_DOWNLOAD);
        try {
            MavenSyncConsole syncConsole = MavenProjectsManager.getInstance(project).getSyncConsole();
            embedder.customizeForResolve(syncConsole, new MavenProgressIndicator(indicator));
            List<MavenRemoteRepository> remoteRepositories = convertRepositories(repositories);
            List<MavenArtifact> firstResult = embedder.resolveTransitively(
                Collections.singletonList(new MavenArtifactInfo(mavenId, "jar", null)), remoteRepositories);
            for (MavenArtifact artifact : firstResult) {
                if (!artifact.isResolved()) {
                    continue;
                }
                if (MavenConstants.SCOPE_TEST.equals(artifact.getScope())) {
                    continue;
                }
                result.add(artifact);
            }
            // download docs & sources
            if (!extraTypes.isEmpty()) {
                Set<String> allowedClassifiers = new HashSet<>();
                Collection<MavenArtifactInfo> resolve = new LinkedHashSet<>();
                for (MavenExtraArtifactType extraType : extraTypes) {
                    allowedClassifiers.add(extraType.getDefaultClassifier());
                    resolve.add(new MavenArtifactInfo(mavenId, extraType.getDefaultExtension(), extraType.getDefaultClassifier()));
                    for (MavenArtifact artifact : firstResult) {
                        if (MavenConstants.SCOPE_TEST.equals(artifact.getScope())) {
                            continue;
                        }
                        resolve.add(new MavenArtifactInfo(
                            artifact.getMavenId(),
                            extraType.getDefaultExtension(),
                            extraType.getDefaultClassifier()
                        ));
                    }
                }
                List<MavenArtifact> secondResult = embedder.resolveTransitively(new ArrayList<>(resolve), remoteRepositories);
                for (MavenArtifact artifact : secondResult) {
                    if (!artifact.isResolved()) {
                        continue;
                    }
                    if (MavenConstants.SCOPE_TEST.equals(artifact.getScope())) {
                        continue;
                    }
                    if (!allowedClassifiers.contains(artifact.getClassifier())) {
                        continue;
                    }
                    result.add(artifact);
                }
            }
        }
        catch (MavenProcessCanceledException e) {
            cancelled = true;
        }
        finally {
            manager.release(embedder);
            if (!cancelled) {
                Application.get().invokeAndWait(() -> resultProcessor.accept(new ArrayList<>(result)), indicator.getModalityState());
            }
        }
    }

    private static List<MavenRemoteRepository> convertRepositories(Collection<MavenRepositoryInfo> infos) {
        List<MavenRemoteRepository> result = new ArrayList<>(infos.size());
        for (MavenRepositoryInfo each : infos) {
            if (each.getUrl() != null) {
                result.add(new MavenRemoteRepository(each.getId(), each.getName(), each.getUrl(), null, null, null));
            }
        }
        return result;
    }

    public static MavenId getMavenId(String coord) {
        String[] parts = coord.split(":");
        return new MavenId(
            parts.length > 0 ? parts[0] : null,
            parts.length > 1 ? parts[1] : null,
            parts.length > 2 ? parts[2] : null
        );
    }
}
