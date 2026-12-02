// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package consulo.maven.autolink;

import consulo.annotation.component.ExtensionImpl;
import consulo.disposer.Disposable;
import consulo.externalSystem.autolink.ExternalSystemProjectLinkListener;
import consulo.externalSystem.autolink.ExternalSystemUnlinkedProjectAware;
import consulo.externalSystem.model.ProjectSystemId;
import consulo.maven.rt.server.common.model.MavenConstants;
import consulo.project.Project;
import consulo.util.lang.Pair;
import consulo.virtualFileSystem.LocalFileSystem;
import consulo.virtualFileSystem.VirtualFile;
import jakarta.annotation.Nonnull;
import org.jetbrains.idea.maven.buildtool.MavenSyncSpec;
import org.jetbrains.idea.maven.project.MavenProject;
import org.jetbrains.idea.maven.project.MavenProjectChanges;
import org.jetbrains.idea.maven.project.MavenProjectsManager;
import org.jetbrains.idea.maven.project.MavenProjectsTree;
import org.jetbrains.idea.maven.utils.MavenUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

@ExtensionImpl
public class MavenUnlinkedProjectAware implements ExternalSystemUnlinkedProjectAware {
    @Nonnull
    @Override
    public ProjectSystemId getSystemId() {
        return MavenUtil.SYSTEM_ID;
    }

    @Nonnull
    @Override
    public String[] buildFileExtensions() {
        return new String[]{"xml"};
    }

    @Override
    public boolean isBuildFile(@Nonnull Project project, @Nonnull VirtualFile buildFile) {
        return !buildFile.isDirectory() && MavenConstants.POM_XML.equals(buildFile.getName());
    }

    @Override
    public boolean isLinkedProject(@Nonnull Project project, @Nonnull String externalProjectPath) {
        MavenProjectsManager mavenProjectsManager = MavenProjectsManager.getInstance(project);
        Path projectPath = Path.of(externalProjectPath);
        for (String originalFile : mavenProjectsManager.getState().originalFiles) {
            if (isSameDirectory(Path.of(originalFile).getParent(), projectPath)) {
                return true;
            }
        }
        for (MavenProject mavenProject : mavenProjectsManager.getProjects()) {
            if (isSameDirectory(Path.of(mavenProject.getDirectory()), projectPath)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSameDirectory(Path directory, Path projectPath) {
        if (directory == null) {
            return false;
        }
        try {
            return Files.isSameFile(directory, projectPath);
        }
        catch (IOException e) {
            return false;
        }
    }

    @Nonnull
    @Override
    public Set<String> getLinkedProjectsPaths(@Nonnull Project project) {
        Set<String> paths = new HashSet<>();
        for (MavenProject mavenProject : MavenProjectsManager.getInstance(project).getProjects()) {
            paths.add(mavenProject.getDirectory());
        }
        return paths;
    }

    @Override
    public void subscribe(@Nonnull Project project, @Nonnull ExternalSystemProjectLinkListener listener, @Nonnull Disposable parentDisposable) {
        MavenProjectsManager.getInstance(project).addProjectsTreeListener(new ProjectsTreeListener(project, listener), parentDisposable);
    }

    @Nonnull
    @Override
    public CompletableFuture<?> linkAndLoadProjectAsync(@Nonnull Project project, @Nonnull String externalProjectPath) {
        Path pomPath = Path.of(externalProjectPath, MavenConstants.POM_XML);
        VirtualFile pom = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(pomPath);
        if (pom == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("No " + MavenConstants.POM_XML + " at " + externalProjectPath));
        }

        MavenProjectsManager manager = MavenProjectsManager.getInstance(project);
        manager.addManagedFilesOrUnignoreNoUpdate(List.of(pom));
        return manager.scheduleUpdateAllMavenProjects(MavenSyncSpec.full("MavenUnlinkedProjectAware.linkAndLoadProjectAsync"));
    }

    @Nonnull
    @Override
    public CompletableFuture<?> unlinkProject(@Nonnull Project project, @Nonnull String externalProjectPath) {
        VirtualFile pom = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Path.of(externalProjectPath, MavenConstants.POM_XML));
        if (pom != null) {
            MavenProjectsManager.getInstance(project).removeManagedFiles(List.of(pom));
        }
        return CompletableFuture.completedFuture(null);
    }

    private static final class ProjectsTreeListener implements MavenProjectsTree.Listener {
        private final MavenProjectsManager myMavenProjectsManager;
        private final ExternalSystemProjectLinkListener myListener;
        private Set<String> myMavenProjects;

        private ProjectsTreeListener(Project project, ExternalSystemProjectLinkListener listener) {
            myMavenProjectsManager = MavenProjectsManager.getInstance(project);
            myListener = listener;
            myMavenProjects = getMavenProjectPaths();
        }

        @Override
        public void projectsUpdated(List<Pair<MavenProject, MavenProjectChanges>> updated, List<MavenProject> deleted) {
            for (Pair<MavenProject, MavenProjectChanges> pair : updated) {
                String directory = pair.getFirst().getDirectory();
                if (!myMavenProjects.contains(directory)) {
                    myListener.onProjectLinked(directory);
                }
            }
            for (MavenProject mavenProject : deleted) {
                myListener.onProjectUnlinked(mavenProject.getDirectory());
            }
            myMavenProjects = getMavenProjectPaths();
        }

        private Set<String> getMavenProjectPaths() {
            Set<String> paths = new HashSet<>();
            for (MavenProject mavenProject : myMavenProjectsManager.getProjects()) {
                paths.add(mavenProject.getDirectory());
            }
            return paths;
        }
    }
}
