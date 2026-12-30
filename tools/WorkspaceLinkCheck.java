import java.util.Random;
import me.rerere.rikkahub.data.repository.WorkspaceLink;

public final class WorkspaceLinkCheck {
    static void verify(String link, String expected, int step) {
        String result;
        try {
            result = WorkspaceLink.relative(link, "/workspace");
        } catch (IllegalArgumentException e) {
            result = null;
        }
        if (!java.util.Objects.equals(expected, result))
            throw new AssertionError("seed=208 step=" + step + " link=" + link + " expected=" + expected + " actual=" + result);
    }

    public static void main(String[] args) {
        verify("sandbox:/workspace/a%20b/%E4%B8%AD.txt?raw=1#part", "a b/中.txt", 0);
        String[] invalid = {"../", "%2e./", ".%2E/", "%252e%252e/", "%5c", "%2f", "%00", "/", "./", "%FF", "%"};
        Random random = new Random(208);
        for (int i = 1; i <= 1000; i++) {
            String path = "dir" + i + "/a+b.txt";
            boolean valid = random.nextBoolean();
            String segment = valid ? "" : invalid[random.nextInt(invalid.length)];
            verify((random.nextBoolean() ? "sandbox:" : "") + "/workspace/" + segment + path, valid ? path : null, i);
        }
        for (String s : new String[]{"sandbox://host/workspace/file", "file:///workspace/file", "content://host/file",
             "/workspace2/file", "/workspace", "/workspace/", "//host/workspace", "sandbox:///workspace/file", "/etc/passwd"})
            verify(s, null, 1001);
        System.out.println("WorkspaceLink passed 1010 cases (seed=208)");
    }
}
