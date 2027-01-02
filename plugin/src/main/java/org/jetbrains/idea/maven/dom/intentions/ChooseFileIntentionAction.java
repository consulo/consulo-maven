/*
 * Copyright 2000-2012 JetBrains s.r.o.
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
package org.jetbrains.idea.maven.dom.intentions;

import consulo.annotation.access.RequiredReadAction;
import consulo.annotation.component.ExtensionImpl;
import consulo.application.Result;
import consulo.codeEditor.Editor;
import consulo.fileChooser.FileChooserDescriptor;
import consulo.fileChooser.FileChooserFactory;
import consulo.language.Language;
import consulo.language.editor.WriteCommandAction;
import consulo.language.editor.intention.IntentionContext;
import consulo.language.editor.intention.SingleFixIntentionTool;
import consulo.language.psi.PsiElement;
import consulo.language.psi.PsiFile;
import consulo.language.psi.PsiManager;
import consulo.language.psi.PsiUtilCore;
import consulo.language.psi.util.PsiTreeUtil;
import consulo.localize.LocalizeValue;
import consulo.project.Project;
import consulo.ui.annotation.RequiredUIAccess;
import consulo.virtualFileSystem.VirtualFile;
import consulo.xml.dom.DomElement;
import consulo.xml.dom.DomManager;
import consulo.xml.language.XMLLanguage;
import consulo.xml.language.psi.XmlTag;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.idea.maven.dom.MavenDomUtil;
import org.jetbrains.idea.maven.dom.model.MavenDomDependency;
import org.jetbrains.idea.maven.localize.MavenDomLocalize;
import org.jetbrains.idea.maven.localize.MavenLocalize;

import java.util.function.Supplier;

@ExtensionImpl
public class ChooseFileIntentionAction extends SingleFixIntentionTool {
    private Supplier<VirtualFile[]> myFileChooser = null;

    @Override
    public String getId() {
        return "maven.choose.file.intention";
    }

    @Override
    public Language getLanguage() {
        return XMLLanguage.INSTANCE;
    }

    @Override
    public LocalizeValue[] getGroupPath() {
        return new LocalizeValue[]{MavenLocalize.intentionGroupMaven()};
    }

    @Override
    public LocalizeValue getDescription() {
        return MavenLocalize.intentionChooseFileDescription();
    }

    @Nonnull
    @Override
    public LocalizeValue getName() {
        return MavenDomLocalize.intentionChooseFile();
    }

    @Override
    public boolean startInWriteAction() {
        return false;
    }

    @Override
    @RequiredReadAction
    protected @Nullable LocalizeValue getFixName(IntentionContext context) {
        Editor editor = context.editor();
        PsiFile file = context.file();
        if (!MavenDomUtil.isMavenFile(file)) {
            return null;
        }
        MavenDomDependency dep = getDependency(file, editor);
        return dep != null && "system".equals(dep.getScope().getStringValue()) ? getName() : null;
    }

    @Override
    @RequiredUIAccess
    protected void applyFix(IntentionContext context) {
        Project project = context.project();
        Editor editor = context.editor();
        PsiFile file = context.file();
        final MavenDomDependency dep = getDependency(file, editor);

        if (myFileChooser != null) {
            setSystemPath(project, dep, myFileChooser.get());
            return;
        }

        final FileChooserDescriptor descriptor = new FileChooserDescriptor(true, false, true, true, false, false);
        final PsiFile currentValue = dep != null ? dep.getSystemPath().getValue() : null;
        final VirtualFile currentFile = currentValue == null ? null : currentValue.getVirtualFile();
        FileChooserFactory.getInstance()
            .newBuilder(descriptor)
            .project(project)
            .toSelect(currentFile == null ? null : currentFile.getFileSystem().getNioPath(currentFile))
            .showMultipleAsVirtualFiles()
            .whenComplete((files, error) -> {
                if (error == null) {
                    setSystemPath(project, dep, files.toArray(VirtualFile.EMPTY_ARRAY));
                }
            });
    }

    @RequiredUIAccess
    private static void setSystemPath(Project project, @Nullable MavenDomDependency dep, @Nullable VirtualFile[] files) {
        if (files == null || files.length == 0) {
            return;
        }

        final PsiFile selectedFile = PsiManager.getInstance(project).findFile(files[0]);
        if (selectedFile == null) {
            return;
        }

        if (dep != null) {
            new WriteCommandAction(project) {
                @Override
                protected void run(Result result) throws Throwable {
                    dep.getSystemPath().setValue(selectedFile);
                }
            }.execute();
        }
    }

    @TestOnly
    public void setFileChooser(@Nullable final Supplier<VirtualFile[]> fileChooser) {
        myFileChooser = fileChooser;
    }

    @Nullable
    private static MavenDomDependency getDependency(PsiFile file, Editor editor) {
        PsiElement el = PsiUtilCore.getElementAtOffset(file, editor.getCaretModel().getOffset());

        XmlTag tag = PsiTreeUtil.getParentOfType(el, XmlTag.class, false);
        if (tag == null) {
            return null;
        }

        DomElement dom = DomManager.getDomManager(el.getProject()).getDomElement(tag);
        if (dom == null) {
            return null;
        }

        return dom.getParentOfType(MavenDomDependency.class, false);
    }
}
