package com.mingdai.toTool.screencast;

import com.mingdai.toTool.screencast.IRemoteSubmixCallback;

interface IRemoteSubmixService {
    void start(IRemoteSubmixCallback callback, int sampleRate) = 1;
    void stop() = 2;
    void destroy() = 16777114;
}
