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
package org.jetbrains.idea.maven.dom;

import com.intellij.psi.xml.XmlTag;
import com.intellij.testFramework.MapDataContext;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.fixtures.CodeInsightTestUtil;
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory;
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl;
import consulo.annotation.access.RequiredReadAction;
import consulo.codeEditor.Editor;
import consulo.codeEditor.markup.RangeHighlighter;
import consulo.codeInsight.TargetElementUtilEx;
import consulo.dataContext.DataProvider;
import consulo.ide.impl.find.PsiElement2UsageTargetAdapter;
import consulo.ide.impl.idea.codeInsight.documentation.DocumentationManager;
import consulo.ide.impl.idea.codeInsight.highlighting.HighlightUsagesHandler;
import consulo.ide.impl.idea.util.Function;
import consulo.language.editor.CodeInsightSettings;
import consulo.language.editor.LangDataKeys;
import consulo.language.editor.PlatformDataKeys;
import consulo.language.editor.TargetElementUtil;
import consulo.language.editor.completion.lookup.LookupElement;
import consulo.language.editor.documentation.DocumentationProvider;
import consulo.language.editor.intention.IntentionAction;
import consulo.language.editor.refactoring.rename.PsiElementRenameHandler;
import consulo.language.editor.refactoring.rename.RenameHandler;
import consulo.language.editor.refactoring.rename.RenameHandlerRegistry;
import consulo.language.editor.refactoring.util.CommonRefactoringUtil;
import consulo.language.psi.*;
import consulo.language.psi.search.ReferencesSearch;
import consulo.language.psi.util.PsiTreeUtil;
import consulo.ui.annotation.RequiredUIAccess;
import consulo.usage.UsageTarget;
import consulo.usage.UsageTargetUtil;
import consulo.util.collection.ContainerUtil;
import consulo.util.lang.Comparing;
import consulo.virtualFileSystem.VirtualFile;
import consulo.virtualFileSystem.util.VirtualFileUtil;
import org.jetbrains.idea.maven.MavenImportingTestCase;
import org.jetbrains.idea.maven.dom.inspections.MavenModelInspection;
import org.jetbrains.idea.maven.dom.model.MavenDomProjectModel;
import org.jetbrains.idea.maven.dom.references.MavenPsiElementWrapper;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.*;

public abstract class MavenDomTestCase extends MavenImportingTestCase {
    protected CodeInsightTestFixture myFixture;
    private final Map<VirtualFile, Long> myConfigTimestamps = new HashMap<>();
    private boolean myOriginalAutoCompletion;

    @Override
    protected void setUpFixtures() throws Exception {
        myTestFixture = IdeaTestFixtureFactory.getFixtureFactory().createFixtureBuilder(getName()).getFixture();

        myFixture = IdeaTestFixtureFactory.getFixtureFactory().createCodeInsightFixture(myTestFixture);
        myFixture.setUp();
        ((CodeInsightTestFixtureImpl) myFixture).canChangeDocumentDuringHighlighting(true); // org.jetbrains.idea.maven.utils.MavenRehighlighter

        myFixture.enableInspections(MavenModelInspection.class);

        myOriginalAutoCompletion = CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION;
        CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION = false;
    }

    @Override
    protected void tearDownFixtures() throws Exception {
        CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION = myOriginalAutoCompletion;
        myFixture.tearDown();
        myFixture = null;
        myConfigTimestamps.clear();
    }

    @RequiredReadAction
    protected PsiFile findPsiFile(VirtualFile f) {
        return PsiManager.getInstance(myProject).findFile(f);
    }

    protected void configTest(VirtualFile f) throws IOException {
        if (Comparing.equal(myConfigTimestamps.get(f), f.getTimeStamp())) {
            return;
        }
        myFixture.configureFromExistingVirtualFile(f);
        myConfigTimestamps.put(f, f.getTimeStamp());
    }

    protected void type(VirtualFile f, char c) throws IOException {
        configTest(f);
        myFixture.type(c);
    }

    @RequiredReadAction
    protected PsiReference getReferenceAtCaret(VirtualFile f) throws IOException {
        configTest(f);
        return findPsiFile(f).findReferenceAt(getEditorOffset(f));
    }

    @RequiredReadAction
    protected PsiReference getReferenceAt(VirtualFile f, int offset) throws IOException {
        configTest(f);
        return findPsiFile(f).findReferenceAt(offset);
    }

    @RequiredReadAction
    protected PsiElement getElementAtCaret(VirtualFile f) throws IOException {
        configTest(f);
        return findPsiFile(f).findElementAt(getEditorOffset(f));
    }

    protected Editor getEditor() throws IOException {
        return getEditor(myProjectPom);
    }

    protected Editor getEditor(VirtualFile f) throws IOException {
        configTest(f);
        return myFixture.getEditor();
    }

    protected int getEditorOffset() throws IOException {
        return getEditorOffset(myProjectPom);
    }

    protected int getEditorOffset(VirtualFile f) throws IOException {
        return getEditor(f).getCaretModel().getOffset();
    }

    protected PsiFile getTestPsiFile() throws IOException {
        return getTestPsiFile(myProjectPom);
    }

    private PsiFile getTestPsiFile(VirtualFile f) throws IOException {
        configTest(f);
        return myFixture.getFile();
    }

    @RequiredReadAction
    protected XmlTag findTag(String path) {
        return findTag(myProjectPom, path);
    }

    @RequiredReadAction
    protected XmlTag findTag(VirtualFile file, String path) {
        return findTag(file, path, MavenDomProjectModel.class);
    }

    @RequiredReadAction
    protected XmlTag findTag(VirtualFile file, String path, Class<? extends MavenDomElement> clazz) {
        MavenDomElement model = MavenDomUtil.getMavenDomModel(myProject, file, clazz);
        assertNotNull("Model is not of " + clazz, model);
        return MavenDomUtil.findTag(model, path);
    }

    @RequiredReadAction
    protected void assertNoReferences(VirtualFile file, Class refClass) throws IOException {
        PsiReference ref = getReferenceAtCaret(file);
        if (ref == null) {
            return;
        }
        PsiReference[] refs = ref instanceof PsiMultiReference ? ((PsiMultiReference) ref).getReferences() : new PsiReference[]{ref};
        for (PsiReference each : refs) {
            assertFalse(each.toString(), refClass.isInstance(each));
        }
    }

    @RequiredReadAction
    protected void assertUnresolved(VirtualFile file) throws IOException {
        PsiReference ref = Objects.requireNonNull(getReferenceAtCaret(file));
        assertNull(ref.resolve());
    }

    @RequiredReadAction
    protected void assertUnresolved(VirtualFile file, String expectedText) throws IOException {
        PsiReference ref = Objects.requireNonNull(getReferenceAtCaret(file));
        assertNull(ref.resolve());
        assertEquals(expectedText, ref.getCanonicalText());
    }

    @RequiredReadAction
    protected void assertResolved(VirtualFile file, @NonNull PsiElement expected) throws IOException {
        doAssertResolved(file, expected);
    }

    @RequiredReadAction
    protected @Nullable PsiReference getReference(VirtualFile file, @NonNull String referenceText) throws IOException {
        String text = VirtualFileUtil.loadText(file);
        int index = text.indexOf(referenceText);
        assert index >= 0;

        assert text.indexOf(referenceText, index + referenceText.length()) == -1
            : "Reference text '" + referenceText + "' occurs more than one times";

        return getReferenceAt(file, index);
    }

    @RequiredReadAction
    protected @Nullable PsiReference getReference(VirtualFile file, @NonNull String referenceText, int index) throws IOException {
        String text = VirtualFileUtil.loadText(file);
        int k = -1;

        do {
            k = text.indexOf(referenceText, k + 1);
            assert k >= 0 : index;
        }
        while (--index >= 0);

        return getReferenceAt(file, k);
    }

    @RequiredReadAction
    protected @Nullable PsiElement resolveReference(VirtualFile file, @NonNull String referenceText) throws IOException {
        PsiReference ref = Objects.requireNonNull(getReference(file, referenceText));

        PsiElement resolved = ref.resolve();
        if (resolved instanceof MavenPsiElementWrapper wrapper) {
            resolved = wrapper.getWrappee();
        }

        return resolved;
    }

    @RequiredReadAction
    protected void assertResolved(VirtualFile file, @NonNull PsiElement expected, String expectedText) throws IOException {
        PsiReference ref = doAssertResolved(file, expected);
        assertEquals(expectedText, ref.getCanonicalText());
    }

    @RequiredReadAction
    private PsiReference doAssertResolved(VirtualFile file, PsiElement expected) throws IOException {
        assertNotNull("expected reference is null", expected);

        PsiReference ref = getReferenceAtCaret(file);
        assertNotNull(ref);
        PsiElement resolved = ref.resolve();
        if (resolved instanceof MavenPsiElementWrapper wrapper) {
            resolved = wrapper.getWrappee();
        }
        assertEquals(expected, resolved);
        return ref;
    }

    protected void assertCompletionVariants(VirtualFile f, String... expected) throws IOException {
        List<String> actual = getCompletionVariants(f);
        assertUnorderedElementsAreEqual(actual, expected);
    }

    protected void assertCompletionVariantsInclude(VirtualFile f, String... expected) throws IOException {
        assertContain(getCompletionVariants(f), expected);
    }

    protected void assertCompletionVariantsDoNotInclude(VirtualFile f, String... expected) throws IOException {
        assertDoNotContain(getCompletionVariants(f), expected);
    }

    protected List<String> getCompletionVariants(VirtualFile f) throws IOException {
        configTest(f);
        LookupElement[] variants = myFixture.completeBasic();

        List<String> result = new ArrayList<>();
        for (LookupElement each : variants) {
            result.add(each.getLookupString());
        }
        return result;
    }

    @RequiredReadAction
    protected void assertDocumentation(String expectedText) throws IOException {
        PsiElement originalElement = getElementAtCaret(myProjectPom);
        PsiElement targetElement = DocumentationManager.getInstance(myProject)
            .findTargetElement(getEditor(), getTestPsiFile(), originalElement);

        DocumentationProvider provider = DocumentationManager.getProviderFromElement(targetElement);
        assertEquals(expectedText, provider.generateDoc(targetElement, originalElement));

        // should work for lookup as well as for tags
        PsiElement lookupElement = provider.getDocumentationElementForLookupItem(
            PsiManager.getInstance(myProject),
            originalElement.getText(),
            originalElement
        );
        assertSame(targetElement, lookupElement);
    }

    protected void checkHighlighting() throws IOException {
        checkHighlighting(myProjectPom);
    }

    protected void checkHighlighting(VirtualFile f) throws IOException {
        checkHighlighting(f, true, true, true);
    }

    protected void checkHighlighting(VirtualFile f, boolean checkWarnings, boolean checkInfos, boolean checkWeakWarnings)
        throws IOException {
        configTest(myProjectPom);
        try {
            myFixture.testHighlighting(checkWarnings, checkInfos, checkWeakWarnings, f);
        }
        catch (Throwable throwable) {
            throw new RuntimeException(throwable);
        }
    }

    protected IntentionAction getIntentionAtCaret(String intentionName) throws IOException {
        return getIntentionAtCaret(myProjectPom, intentionName);
    }

    protected IntentionAction getIntentionAtCaret(VirtualFile pomFile, String intentionName) throws IOException {
        configTest(pomFile);
        try {
            List<IntentionAction> intentions = myFixture.getAvailableIntentions();

            return CodeInsightTestUtil.findIntentionByText(intentions, intentionName);
        }
        catch (Throwable throwable) {
            throw new RuntimeException(throwable);
        }
    }

    @RequiredUIAccess
    protected void assertRenameResult(String value, String expectedXml) throws Exception {
        doRename(myProjectPom, value);
        assertEquals(createPomXml(expectedXml), getTestPsiFile(myProjectPom).getText());
    }

    @RequiredUIAccess
    protected void doRename(VirtualFile f, String value) throws IOException {
        MapDataContext context = createRenameDataContext(f, value);
        RenameHandler renameHandler = RenameHandlerRegistry.getInstance().getRenameHandler(context);
        assertNotNull(renameHandler);

        invokeRename(context, renameHandler);
    }

    @RequiredUIAccess
    protected void assertCannotRename() throws Exception {
        MapDataContext context = createRenameDataContext(myProjectPom, "new name");
        RenameHandler handler = RenameHandlerRegistry.getInstance().getRenameHandler(context);
        if (handler == null) {
            return;
        }
        try {
            invokeRename(context, handler);
        }
        catch (CommonRefactoringUtil.RefactoringErrorHintException e) {
            if (!e.getMessage().startsWith("Cannot perform refactoring.")) {
                throw e;
            }
        }
    }

    @RequiredUIAccess
    private void invokeRename(MapDataContext context, RenameHandler renameHandler) {
        renameHandler.invoke(myProject, PsiElement.EMPTY_ARRAY, context);
    }

    @RequiredReadAction
    private MapDataContext createDataContext(VirtualFile f) throws IOException {
        MapDataContext context = new MapDataContext();
        context.put(PlatformDataKeys.EDITOR, getEditor(f));
        context.put(LangDataKeys.PSI_FILE, getTestPsiFile(f));
        context.put(
            LangDataKeys.PSI_ELEMENT,
            TargetElementUtil.findTargetElement(
                getEditor(f),
                Set.of(TargetElementUtilEx.REFERENCED_ELEMENT_ACCEPTED, TargetElementUtilEx.ELEMENT_NAME_ACCEPTED)
            )
        );
        return context;
    }

    @RequiredReadAction
    private MapDataContext createRenameDataContext(VirtualFile f, String value) throws IOException {
        MapDataContext context = createDataContext(f);
        context.put(PsiElementRenameHandler.DEFAULT_NAME, value);
        return context;
    }

    @RequiredReadAction
    protected void assertSearchResults(VirtualFile file, PsiElement... expected) throws IOException {
        assertUnorderedElementsAreEqual(search(file), expected);
    }

    @RequiredReadAction
    protected void assertSearchResultsInclude(VirtualFile file, PsiElement... expected) throws IOException {
        assertContain(search(file), expected);
    }

    @RequiredReadAction
    protected List<PsiElement> search(VirtualFile file) throws IOException {
        MapDataContext context = createDataContext(file);
        UsageTarget[] targets = UsageTargetUtil.findUsageTargets((DataProvider) dataId -> context.getData(dataId));
        PsiElement target = ((PsiElement2UsageTargetAdapter) targets[0]).getElement();
        List<PsiReference> result = new ArrayList<>(ReferencesSearch.search(target).findAll());
        return ContainerUtil.map(result, PsiReference::getElement);
    }

    @RequiredUIAccess
    protected void assertHighlighted(VirtualFile file, HighlightInfo... expected) throws IOException {
        Editor editor = getEditor(file);
        HighlightUsagesHandler.invoke(myProject, editor, getTestPsiFile(file));

        RangeHighlighter[] highlighters = editor.getMarkupModel().getAllHighlighters();
        List<HighlightInfo> actual = new ArrayList<>();
        for (RangeHighlighter each : highlighters) {
            if (!each.isValid()) {
                continue;
            }
            int offset = each.getStartOffset();
            PsiElement element = getTestPsiFile(file).findElementAt(offset);
            element = PsiTreeUtil.getParentOfType(element, XmlTag.class);
            String text = editor.getDocument().getText().substring(offset, each.getEndOffset());
            actual.add(new HighlightInfo(element, text));
        }

        assertUnorderedElementsAreEqual(actual, expected);
    }

    protected record HighlightInfo(PsiElement element, String text) {
    }
}