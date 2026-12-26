package com.notmyover.client;

import java.util.List;

/** Result of analysing a crash: what happened, who is probably guilty and what to do. */
public final class CrashDiagnosis {
	/** Short human-readable category, e.g. "Не хватило памяти (OutOfMemoryError)". */
	public final String categoryTitle;
	/** "java.lang.NullPointerException: Cannot invoke ..." (root cause). */
	public final String exceptionLine;
	/** First stack frame of the root cause. */
	public final String locationLine;
	/** "Вероятный виновник: Some Mod (somemod)" or a fallback explanation. */
	public final String culpritLine;
	/** Short advice lines (Russian). */
	public final List<String> hints;
	/** Top technical stack frames. */
	public final List<String> frames;
	/** Vanilla crash report title, e.g. "Ticking entity". */
	public final String reportTitle;

	public CrashDiagnosis(String categoryTitle, String exceptionLine, String locationLine, String culpritLine,
						  List<String> hints, List<String> frames, String reportTitle) {
		this.categoryTitle = categoryTitle;
		this.exceptionLine = exceptionLine;
		this.locationLine = locationLine;
		this.culpritLine = culpritLine;
		this.hints = hints;
		this.frames = frames;
		this.reportTitle = reportTitle;
	}
}
