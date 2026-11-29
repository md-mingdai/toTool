package com.mingdai.toTool.screencast;

oneway interface IRemoteSubmixCallback {
    void onPcm(in byte[] data);
    void onError(String message);
}
