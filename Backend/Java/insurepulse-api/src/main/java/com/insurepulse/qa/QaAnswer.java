package com.insurepulse.qa;

import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

record QaAnswer(Status status, Reason reason, Intent intent, OffsetDateTime asOf, List<Ref> refs) {
    enum Status { answered, sources, refused }
    enum Reason { ok, insufficient, invalid_citation, unsupported, model_unavailable }
    enum Intent { documents, feedback, mixed, latest, unsupported }
    enum Kind { document, feedback }
    record Ref(Kind kind, UUID id, int version, Integer ordinal, String quote) {
        boolean valid() {
            return kind != null && id != null && version > 0 && quote != null && !quote.isBlank()
                    && quote.codePointCount(0, quote.length()) <= 512
                    && (kind == Kind.document ? ordinal != null && ordinal > 0 : ordinal == null);
        }

        boolean matches(String source) {
            if (quote.equals(source)) return true;
            for (String sentence : source.split("(?<=[。！？!?])|\\n")) {
                if (quote.equals(sentence.strip())) return true;
            }
            return false;
        }
    }

    boolean valid() {
        if (status == null || reason == null || intent == null || asOf == null || refs == null) return false;
        if (status == Status.refused) {
            return refs.isEmpty() && Set.of(Reason.insufficient, Reason.invalid_citation, Reason.unsupported).contains(reason);
        }
        if (intent == Intent.unsupported || refs.isEmpty() || refs.size() > 3
                || reason != (status == Status.answered ? Reason.ok : Reason.model_unavailable)) return false;
        var seen = new HashSet<String>();
        for (var ref : refs) {
            if (ref == null || !ref.valid() || !seen.add(ref.kind() + ":" + ref.id() + ":" + ref.ordinal())) return false;
            if (intent != Intent.mixed && (intent == Intent.documents) != (ref.kind() == Kind.document)) return false;
        }
        return true;
    }
}
