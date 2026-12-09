package consulo.maven.compiler;

import consulo.compiler.CompileContext;
import consulo.compiler.CompilerMessageCategory;
import consulo.localize.LocalizeValue;
import consulo.virtualFileSystem.util.VirtualFileUtil;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the messages of the compiler plugin in the output of a Maven build.
 *
 * @author VISTALL
 * @since 2026-12-09
 */
final class MavenBuildOutputParser {
    private static final Pattern MESSAGE = Pattern.compile("^\\[(ERROR|WARNING)\\] (/.+|[A-Za-z]:.+):\\[(\\d+),(\\d+)\\] (?:error: |warning: )?(.*)$");
    private static final Pattern ANSI = Pattern.compile("\u001B\\[[;\\d]*m");

    private final CompileContext myContext;
    private final StringBuilder myLine = new StringBuilder();
    // Maven repeats the errors at the end of the build
    private final Set<String> myReported = new HashSet<>();
    private int myErrorCount;

    MavenBuildOutputParser(CompileContext context) {
        myContext = context;
    }

    synchronized void accept(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                flush();
            }
            else if (c != '\r') {
                myLine.append(c);
            }
        }
    }

    synchronized void flush() {
        String line = ANSI.matcher(myLine).replaceAll("");
        myLine.setLength(0);

        Matcher matcher = MESSAGE.matcher(line);
        if (!matcher.matches() || !myReported.add(line)) {
            return;
        }

        boolean error = "ERROR".equals(matcher.group(1));
        if (error) {
            myErrorCount++;
        }
        myContext.newMessage(error ? CompilerMessageCategory.ERROR : CompilerMessageCategory.WARNING, LocalizeValue.of(matcher.group(5)))
            .url(VirtualFileUtil.pathToUrl(matcher.group(2)))
            .position(Integer.parseInt(matcher.group(3)), Integer.parseInt(matcher.group(4)))
            .add();
    }

    synchronized int getErrorCount() {
        return myErrorCount;
    }
}
