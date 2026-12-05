/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.video;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.localization.ContentCountry;
import org.schabi.newpipe.extractor.localization.Localization;
import org.schabi.newpipe.extractor.stream.Description;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Run on API 29 and 30: a host JVM test cannot expose missing Android library methods. */
@RunWith(AndroidJUnit4.class)
public class NewPipeJavaApiCompatibilityTest {
    @Test
    public void youtubeSuggestionsUseCompatibleImmutableCollector() throws Exception {
        final Downloader previous = NewPipe.getDownloader();
        final Localization language = NewPipe.getPreferredLocalization();
        final ContentCountry country = NewPipe.getPreferredContentCountry();
        final Downloader fixture = new Downloader() {
            @Override
            public Response execute(final Request request) {
                assertTrue(request.url().startsWith(
                        "https://suggestqueries-clients6.youtube.com/complete/search"));
                return new Response(200, "OK",
                        Collections.singletonMap("Content-Type",
                                Collections.singletonList("application/json")),
                        "[\"test\",[[\"first result\"],[\" \"],[\"second result\"]]]",
                        request.url());
            }
        };
        try {
            NewPipe.init(fixture, new Localization("en", "GB"));
            // Invoke the dependency in the target APK, rather than a copy of the collector here.
            final List<String> suggestions = ServiceList.YouTube.getSuggestionExtractor()
                    .suggestionList("test");
            assertEquals(Arrays.asList("first result", "second result"), suggestions);
            try {
                suggestions.add("unexpected");
                fail("The desugared collector must preserve the immutable-list contract");
            } catch (final UnsupportedOperationException expected) {
                // Same contract as Collectors.toUnmodifiableList().
            }
        } finally {
            NewPipe.init(previous, language, country);
        }
    }

    @Test
    public void descriptionNullFallbackWorksOnAndroid10() {
        // Objects.requireNonNullElse() is unavailable on API 29 without desugaring/backporting.
        assertEquals("", new Description(null, Description.PLAIN_TEXT).getContent());
    }
}
