package com.kisslink.plugin;

import com.atak.plugins.impl.AbstractPlugin;
import com.atak.plugins.impl.PluginContextProvider;

import gov.tak.api.plugin.IServiceController;

public class KissLinkLifecycle extends AbstractPlugin {
    public KissLinkLifecycle(IServiceController controller) {
        super(controller,
                new KissLinkTool(controller.getService(PluginContextProvider.class)
                        .getPluginContext()),
                new KissLinkMapComponent());
    }
}
