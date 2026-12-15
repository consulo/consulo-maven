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
package org.jetbrains.idea.maven.navigator;

import consulo.navigation.OpenFileDescriptorFactory;
import consulo.util.concurrent.coroutine.Coroutine;
import consulo.navigation.NavigationResult;
import consulo.navigation.NavigationRequest;
import consulo.annotation.access.RequiredReadAction;
import consulo.language.psi.PsiFile;
import consulo.language.psi.PsiManager;
import consulo.maven.rt.server.common.model.MavenArtifact;
import consulo.maven.rt.server.common.model.MavenId;
import consulo.navigation.Navigatable;
import consulo.navigation.NavigatableAdapter;
import consulo.project.Project;
import consulo.util.lang.Comparing;
import consulo.virtualFileSystem.LocalFileSystem;
import consulo.virtualFileSystem.VirtualFile;
import consulo.xml.language.psi.XmlDocument;
import consulo.xml.language.psi.XmlFile;
import consulo.xml.language.psi.XmlTag;
import org.jetbrains.idea.maven.dom.MavenDomProjectProcessorUtils;
import org.jetbrains.idea.maven.dom.MavenDomUtil;
import org.jetbrains.idea.maven.dom.model.MavenDomDependencies;
import org.jetbrains.idea.maven.dom.model.MavenDomDependency;
import org.jetbrains.idea.maven.dom.model.MavenDomProjectModel;
import org.jetbrains.idea.maven.project.MavenProjectsManager;
import org.jetbrains.idea.maven.utils.MavenArtifactUtil;
import org.jetbrains.idea.maven.utils.MavenUtil;

import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import java.io.File;

/**
 * @author Konstantin Bulenkov
 */
public class MavenNavigationUtil {
    private static final String ARTIFACT_ID = "artifactId";

    private MavenNavigationUtil() {
    }

    @Nullable
    @RequiredReadAction
    public static Navigatable createNavigatableForPom(final Project project, final VirtualFile file) {
        if (file == null || !file.isValid()) {
            return null;
        }
        final PsiFile result = PsiManager.getInstance(project).findFile(file);
        return result == null ? null : new NavigatableAdapter() {
            @Override
            public Coroutine<NavigationRequest, NavigationResult> navigateAsync() {
                return Navigatable.navigationTo(request -> pomTarget());
            }

            @RequiredReadAction
            private Navigatable pomTarget() {
                int offset = 0;
                if (result instanceof XmlFile xmlFile) {
                    final XmlDocument xml = xmlFile.getDocument();
                    if (xml != null) {
                        final XmlTag rootTag = xml.getRootTag();
                        if (rootTag != null) {
                            final XmlTag[] id = rootTag.findSubTags(ARTIFACT_ID, rootTag.getNamespace());
                            if (id.length > 0) {
                                offset = id[0].getValue().getTextRange().getStartOffset();
                            }
                        }
                    }
                }
                return OpenFileDescriptorFactory.getInstance(project).builder(file).offset(offset).build();
            }
        };
    }

    @Nullable
    public static Navigatable createNavigatableForDependency(final Project project, final VirtualFile file, final MavenArtifact artifact) {
        return new NavigatableAdapter() {
            @Override
            public Coroutine<NavigationRequest, NavigationResult> navigateAsync() {
                return Navigatable.navigationTo(request -> dependencyTarget());
            }

            @Nullable
            @RequiredReadAction
            private Navigatable dependencyTarget() {
                if (!file.isValid()) {
                    return null;
                }

                MavenDomProjectModel projectModel = MavenDomUtil.getMavenDomProjectModel(project, file);
                if (projectModel == null) {
                    return null;
                }

                MavenDomDependency dependency = findDependency(projectModel, artifact);
                if (dependency == null) {
                    return null;
                }

                XmlTag artifactId = dependency.getArtifactId().getXmlTag();
                if (artifactId == null) {
                    return null;
                }

                return OpenFileDescriptorFactory.getInstance(project)
                    .builder(artifactId.getContainingFile().getVirtualFile())
                    .offset(artifactId.getTextOffset() + artifactId.getName().length() + 2)
                    .build();
            }
        };
        //final File pom = MavenArtifactUtil.getArtifactFile(myProjectsManager.getLocalRepository(), artifact.getMavenId());
        //final VirtualFile vPom;
        //if (pom.exists()) {
        //vPom = LocalFileSystem.getInstance().findFileByIoFile(pom);
        //} else {
        //  final MavenProject mp = myProjectsManager.findProject(artifact);
        //  vPom = mp == null ? null : mp.getFile();
        //}
        //if (vPom != null) {
        //  return new Navigatable.Adapter() {
        //    public void navigate(boolean requestFocus) {
        //      int offset = 0;
        //      try {
        //        int index = new String(vPom.contentsToByteArray()).indexOf("<artifactId>" + artifact.getArtifactId() + "</artifactId>");
        //        if (index != -1) {
        //          offset += index + 12;
        //        }
        //      }
        //      catch (IOException e) {//
        //      }
        //      new OpenFileDescriptor(project, vPom, offset).navigate(requestFocus);
        //    }
        //  };
        //}
        //
        //final Module m = myProjectsManager.findModule(mavenProject);
        //if (m == null) return null;
        //final OrderEntry e = MavenRootModelAdapter.findLibraryEntry(m, artifact);
        //if (e == null) return null;
        //return new Navigatable.Adapter() {
        //  public void navigate(boolean requestFocus) {
        //    ProjectSettingsService.getInstance(project).openProjectLibrarySettings(new NamedLibraryElement(m, e));
        //  }
        //};

    }

    @Nullable
    public static VirtualFile getArtifactFile(Project project, MavenId id) {
        final File file = MavenArtifactUtil.getArtifactFile(MavenProjectsManager.getInstance(project).getLocalRepository(), id);
        return MavenUtil.findRepositoryFile(project, file);
    }

    @Nullable
    public static MavenDomDependency findDependency(@Nonnull MavenDomProjectModel projectDom, @Nonnull final MavenArtifact artifact) {
        MavenDomProjectProcessorUtils.SearchProcessor<MavenDomDependency, MavenDomDependencies> processor =
            new MavenDomProjectProcessorUtils.SearchProcessor<>() {
                @Nullable
                @Override
                protected MavenDomDependency find(MavenDomDependencies element) {
                    for (MavenDomDependency dependency : element.getDependencies()) {
                        if (Comparing.equal(artifact.getGroupId(), dependency.getGroupId().getStringValue())
                            && Comparing.equal(artifact.getArtifactId(), dependency.getArtifactId().getStringValue())) {
                            return dependency;
                        }
                    }

                    return null;
                }
            };

        MavenDomProjectProcessorUtils.processDependencies(projectDom, processor);

        return processor.getResult();
    }
}
