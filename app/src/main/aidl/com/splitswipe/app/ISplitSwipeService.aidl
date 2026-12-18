package com.splitswipe.app;

interface ISplitSwipeService {
    void destroy() = 16777114;
    boolean isRunning() = 1;
    int getPid() = 2;
    boolean installScript(String scriptContent) = 3;
    boolean startScript() = 4;
    boolean stopScript() = 5;
}
