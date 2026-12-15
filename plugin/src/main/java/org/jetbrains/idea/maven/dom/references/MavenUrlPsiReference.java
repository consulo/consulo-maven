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
package org.jetbrains.idea.maven.dom.references;

import consulo.util.concurrent.coroutine.Coroutine;
import consulo.navigation.NavigationResult;
import consulo.navigation.NavigationRequest;
import consulo.navigation.Navigatable;
import consulo.annotation.access.RequiredReadAction;
import consulo.document.util.TextRange;
import consulo.language.impl.psi.FakePsiElement;
import consulo.language.psi.PsiElement;
import consulo.webBrowser.BrowserUtil;

public class MavenUrlPsiReference extends MavenPsiReference {
    public MavenUrlPsiReference(PsiElement element, String text, TextRange range) {
        super(element, text, range);
    }

    @Override
    @RequiredReadAction
    public PsiElement resolve() {
        return new FakePsiElement() {
            @Override
            public PsiElement getParent() {
                return myElement;
            }

            @Override
            @RequiredReadAction
            public String getName() {
                return myText;
            }

            @Override
            public Coroutine<NavigationRequest, NavigationResult> navigateAsync() {
                return Navigatable.uiNavigation(request -> BrowserUtil.launchBrowser(myText));
            }
        };
    }
}