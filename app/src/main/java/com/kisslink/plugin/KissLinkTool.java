package com.kisslink.plugin;

import android.content.Context;

import com.atak.plugins.impl.AbstractPluginTool;
import com.kisslink.plugin.atak.Panel;

public class KissLinkTool extends AbstractPluginTool {
    public KissLinkTool(Context context) {
        super(context, context.getString(R.string.app_name),
                context.getString(R.string.plugin_description),
                context.getResources().getDrawable(R.drawable.ic_kisslink, null), Panel.SHOW);
    }
}
