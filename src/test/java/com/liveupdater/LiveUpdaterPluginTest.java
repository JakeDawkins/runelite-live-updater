package com.liveupdater;

import net.runelite.client.RuneLite;
import net.runelite.client.externalplugins.ExternalPluginManager;

public class LiveUpdaterPluginTest
{
	public static void main(String[] args) throws Exception
	{
		ExternalPluginManager.loadBuiltin(LiveUpdaterPlugin.class);
		RuneLite.main(args);
	}
}
