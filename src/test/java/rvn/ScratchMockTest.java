package rvn;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import org.junit.jupiter.api.Test;

public class ScratchMockTest {

    public static class MyThread extends Thread {
    }

    @Test
    public void testMockThreadSubclass() {
        MyThread t = org.mockito.Mockito.mock(MyThread.class);
        assertNotNull(t);
    }
}