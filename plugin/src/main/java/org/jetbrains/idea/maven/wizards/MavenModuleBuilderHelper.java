/*
 * Copyright 2000-2009 JetBrains s.r.o.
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
package org.jetbrains.idea.maven.wizards;

import consulo.annotation.access.RequiredReadAction;
import consulo.annotation.access.RequiredWriteAction;
import consulo.application.Application;
import consulo.application.Result;
import consulo.application.util.TempFileService;
import consulo.document.Document;
import consulo.document.FileDocumentManager;
import consulo.localize.LocalizeValue;
import consulo.ui.annotation.RequiredUIAccess;
import consulo.util.io.FilePermissionCopier;
import consulo.util.io.FileUtil;
import consulo.language.codeStyle.CodeStyleManager;
import consulo.language.editor.WriteCommandAction;
import consulo.language.editor.util.EditorHelper;
import consulo.language.psi.PsiDocumentManager;
import consulo.language.psi.PsiFile;
import consulo.language.psi.PsiManager;
import consulo.maven.rt.server.common.model.MavenArchetype;
import consulo.maven.rt.server.common.model.MavenConstants;
import consulo.maven.rt.server.common.model.MavenId;
import consulo.project.Project;
import consulo.virtualFileSystem.LocalFileSystem;
import consulo.virtualFileSystem.VirtualFile;
import consulo.virtualFileSystem.util.VirtualFileUtil;
import consulo.xml.language.psi.XmlElement;
import org.jetbrains.idea.maven.dom.MavenDomUtil;
import org.jetbrains.idea.maven.dom.model.MavenDomModule;
import org.jetbrains.idea.maven.dom.model.MavenDomProjectModel;
import org.jetbrains.idea.maven.execution.MavenRunner;
import org.jetbrains.idea.maven.execution.MavenRunnerParameters;
import org.jetbrains.idea.maven.execution.MavenRunnerSettings;
import org.jetbrains.idea.maven.project.MavenProject;
import org.jetbrains.idea.maven.project.MavenProjectsManager;
import org.jetbrains.idea.maven.utils.MavenLog;
import org.jetbrains.idea.maven.utils.MavenUtil;

import jakarta.annotation.Nonnull;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public class MavenModuleBuilderHelper {
    private final MavenId myProjectId;

    private final MavenProject myAggregatorProject;
    private final MavenProject myParentProject;

    private final boolean myInheritGroupId;
    private final boolean myInheritVersion;

    private final MavenArchetype myArchetype;
    private final Map<String, String> myPropertiesToCreateByArtifact;

    private final String myCommandName;

    public MavenModuleBuilderHelper(
        @Nonnull MavenId projectId,
        MavenProject aggregatorProject,
        MavenProject parentProject,
        boolean inheritGroupId,
        boolean inheritVersion,
        MavenArchetype archetype,
        Map<String, String> propertiesToCreateByArtifact,
        String commandName
    ) {
        myProjectId = projectId;
        myAggregatorProject = aggregatorProject;
        myParentProject = parentProject;
        myInheritGroupId = inheritGroupId;
        myInheritVersion = inheritVersion;
        myArchetype = archetype;
        myPropertiesToCreateByArtifact = propertiesToCreateByArtifact;
        myCommandName = commandName;
    }

    @RequiredUIAccess
    public void configure(final Project project, final VirtualFile root, final boolean isInteractive) {
        PsiFile[] psiFiles =
            myAggregatorProject != null ? new PsiFile[]{getPsiFile(project, myAggregatorProject.getFile())} : PsiFile.EMPTY_ARRAY;
        VirtualFile pom = new WriteCommandAction<VirtualFile>(project, myCommandName, psiFiles) {
            @Override
            @RequiredUIAccess
            protected void run(Result<VirtualFile> result) throws Throwable {
                VirtualFile file;
                try {
                    file = root.createChildData(this, MavenConstants.POM_XML);
                    MavenUtil.runOrApplyMavenProjectFileTemplate(project, file, myProjectId, isInteractive);
                    result.setResult(file);
                }
                catch (IOException e) {
                    showError(project, e);
                    return;
                }

                updateProjectPom(project, file);

                if (myAggregatorProject != null) {
                    setPomPackagingForAggregatorProject(project, file);
                }
            }
        }.execute().getResultObject();

        if (pom == null) {
            return;
        }

        if (myAggregatorProject == null) {
            MavenProjectsManager manager = MavenProjectsManager.getInstance(project);
            manager.addManagedFilesOrUnignoreNoUpdate(Collections.singletonList(pom));
        }

        if (myArchetype == null) {
            try {
                VirtualFileUtil.createDirectories(root.getPath() + "/src/main/java");
                VirtualFileUtil.createDirectories(root.getPath() + "/src/main/resources");
                VirtualFileUtil.createDirectories(root.getPath() + "/src/test/java");
            }
            catch (IOException e) {
                MavenLog.LOG.info(e);
            }
        }

        MavenLog.LOG.info(getClass().getSimpleName() + " forceUpdateAllProjectsOrFindAllAvailablePomFiles");
        MavenProjectsManager.getInstance(project).forceUpdateAllProjectsOrFindAllAvailablePomFiles();

        // execute when current dialog is closed (e.g. Project Structure)
        MavenUtil.invokeLater(
            project,
            Application.get().getNoneModalityState(),
            () -> {
                if (!pom.isValid()) {
                    return;
                }

                EditorHelper.openInEditorAsync(getPsiFile(project, pom));
                if (myArchetype != null) {
                    generateFromArchetype(project, pom);
                }
            }
        );
    }

    @RequiredUIAccess
    private void updateProjectPom(final Project project, final VirtualFile pom) {
        if (myParentProject == null) {
            return;
        }

        new WriteCommandAction.Simple(project, myCommandName) {
            @Override
            @RequiredWriteAction
            protected void run() throws Throwable {
                MavenDomProjectModel model = MavenDomUtil.getMavenDomProjectModel(project, pom);
                if (model == null) {
                    return;
                }

                MavenDomUtil.updateMavenParent(model, myParentProject);

                if (myInheritGroupId) {
                    XmlElement el = model.getGroupId().getXmlElement();
                    if (el != null) {
                        el.delete();
                    }
                }
                if (myInheritVersion) {
                    XmlElement el = model.getVersion().getXmlElement();
                    if (el != null) {
                        el.delete();
                    }
                }

                CodeStyleManager.getInstance(project).reformat(getPsiFile(project, pom));

                List<VirtualFile> pomFiles = new ArrayList<>(2);
                pomFiles.add(pom);

                if (!FileUtil.namesEqual(MavenConstants.POM_XML, myParentProject.getFile().getName())) {
                    pomFiles.add(myParentProject.getFile());
                    MavenProjectsManager.getInstance(project).scheduleForceUpdateMavenProject(myParentProject);
                }

                unblockAndSaveDocuments(project, pomFiles.toArray(VirtualFile.EMPTY_ARRAY));
            }
        }.execute();
    }

    @RequiredWriteAction
    private void setPomPackagingForAggregatorProject(Project project, VirtualFile file) {
        VirtualFile aggregatorProjectFile = myAggregatorProject.getFile();
        MavenDomProjectModel model = MavenDomUtil.getMavenDomProjectModel(project, aggregatorProjectFile);
        if (model == null) {
            return;
        }
        model.getPackaging().setStringValue("pom");
        MavenDomModule module = model.getModules().addModule();
        module.setValue(getPsiFile(project, file));
        unblockAndSaveDocuments(project, aggregatorProjectFile);
    }

    private static void unblockAndSaveDocuments(Project project, VirtualFile... files) {
        FileDocumentManager fileDocumentManager = FileDocumentManager.getInstance();
        PsiDocumentManager psiDocumentManager = PsiDocumentManager.getInstance(project);
        for (VirtualFile file : files) {
            Document document = fileDocumentManager.getDocument(file);
            if (document == null) {
                continue;
            }
            psiDocumentManager.doPostponedOperationsAndUnblockDocument(document);
            fileDocumentManager.saveDocument(document);
        }
    }

    @RequiredReadAction
    private PsiFile getPsiFile(Project project, VirtualFile pom) {
        return PsiManager.getInstance(project).findFile(pom);
    }

    private void generateFromArchetype(Project project, VirtualFile pom) {
        Path workingDir;
        try {
            workingDir = project.getApplication().getInstance(TempFileService.class).createTempDirectory("archetype", "tmp");
        }
        catch (IOException e) {
            showError(project, e);
            return;
        }

        MavenRunnerParameters params = new MavenRunnerParameters(
            false,
            workingDir.toString(),
            Collections.singletonList("org.apache.maven.plugins:maven-archetype-plugin:RELEASE:generate"),
            Collections.<String>emptyList()
        );

        MavenRunner runner = MavenRunner.getInstance(project);
        MavenRunnerSettings settings = runner.getState().clone();
        Map<String, String> props = settings.getMavenProperties();

        props.put("interactiveMode", "false");
        //props.put("archetypeGroupId", myArchetype.groupId);
        //props.put("archetypeArtifactId", myArchetype.artifactId);
        //props.put("archetypeVersion", myArchetype.version);
        //if (myArchetype.repository != null) props.put("archetypeRepository", myArchetype.repository);

        //props.put("groupId", myProjectId.getGroupId());
        //props.put("artifactId", myProjectId.getArtifactId());
        //props.put("version", myProjectId.getVersion());

        props.putAll(myPropertiesToCreateByArtifact);

        runner.run(
            params,
            settings,
            () -> copyGeneratedFiles(workingDir, pom, project)
        );
    }

    @RequiredUIAccess
    private void copyGeneratedFiles(Path workingDir, VirtualFile pom, Project project) {
        try {
            FileUtil.copyDir(
                new File(workingDir.toFile(), myProjectId.getArtifactId()),
                new File(pom.getParent().getPath()),
                FilePermissionCopier.BY_NIO2
            );
        }
        catch (IOException e) {
            showError(project, e);
            return;
        }

        FileUtil.delete(workingDir);

        pom.refresh(false, false);
        updateProjectPom(project, pom);

        LocalFileSystem.getInstance().refreshWithoutFileWatcher(true);
    }

    private void showError(Project project, Throwable e) {
        MavenUtil.showError(project, LocalizeValue.localizeTODO("Failed to create a Maven project"), e);
    }
}
