// Project controls, script browsing and a live-code entry in one window.
CodingWindow {
	var <window, <assetEditor, <scriptBrowser, <liveCodeField, <liveStatus;

	*new { |directory| ^super.new.init(directory) }

	init { |directory|
		{
			var screen = Window.screenBounds;
			window = Window("BuMoChi CodingWindow", Rect(30, 30,
				1200.min(screen.width - 60), 1100.min(screen.height - 90)));
			assetEditor = BmcAssetEditor(window, true, { |editor|
				scriptBrowser = ScriptBrowser(directory, window);
				scriptBrowser.targetPortProvider_({ editor.selectedTargetPort });
				editor.targetSelectionAction_({ scriptBrowser.refreshTargets });
				scriptBrowser.refreshTargets;
				scriptBrowser.contentView.layout.margins_(0).spacing_(4);
				liveCodeField = TextView().font_(Font.monospace(13)).fixedHeight_(72)
					.enterInterpretsSelection_(false);
				liveStatus = StaticText().string_("Shift-Enter evaluates live code").fixedHeight_(20);
				liveCodeField.keyDownAction_({ |view, char, modifiers, unicode, keycode, key|
					if(modifiers.isShift and: {
						[13, 10, 3].includes(unicode) or: { [16r1000004, 16r1000005].includes(key) }
					}) { this.evaluateLiveCode; true } { nil }
				});
				window.layout = VLayout(
					[editor.projectView, stretch: 1],
					[scriptBrowser.contentView, stretch: 3],
					HLayout(StaticText().string_("Live code:"), [liveCodeField, stretch: 1]),
					liveStatus
				).spacing_(4);
				window.front;
			});
		}.defer;
		^this
	}

	evaluateLiveCode {
		var result;
		try {
			result = scriptBrowser.evaluateText(liveCodeField.string);
			liveStatus.string_("Live code evaluated");
		} { |error|
			liveStatus.string_(error.errorString);
			error.reportError;
		};
		^result
	}

	close {
		if(scriptBrowser.notNil) { scriptBrowser.close } {
			if(window.notNil) { window.close }
		};
		^this
	}
}
