package com.insurepulse.qa;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static com.insurepulse.qa.QaAnswer.*;
import static org.assertj.core.api.Assertions.assertThat;

class QaAnswerTest {
    private final Ref ref = new Ref(Kind.document, UUID.randomUUID(), 1, 1, "等待期为三十天。");

    @Test
    void preservesWholeSentencesIncludingNegations() {
        assertThat(ref.matches("演示产品。等待期为三十天。")).isTrue();
        assertThat(ref.matches("不能认定等待期为三十天。")).isFalse();
    }

    @Test
    void rejectsWrongKindAndDuplicateCitations() {
        var now = OffsetDateTime.now();
        assertThat(new QaAnswer(Status.answered, Reason.ok, Intent.documents, now, List.of(ref)).valid()).isTrue();
        assertThat(new QaAnswer(Status.answered, Reason.ok, Intent.latest, now, List.of(ref)).valid()).isFalse();
        assertThat(new QaAnswer(Status.answered, Reason.ok, Intent.documents, now, List.of(ref, ref)).valid()).isFalse();
        assertThat(new QaAnswer(Status.answered, Reason.ok, Intent.documents, now, List.of()).valid()).isFalse();
        assertThat(new Ref(Kind.feedback, ref.id(), 1, 1, "错误定位").valid()).isFalse();
    }

    @Test
    void neverAttachesSourcesToRefusals() {
        var now = OffsetDateTime.now();
        assertThat(new QaAnswer(Status.refused, Reason.insufficient, Intent.mixed, now, List.of()).valid()).isTrue();
        assertThat(new QaAnswer(Status.refused, Reason.insufficient, Intent.mixed, now, List.of(ref)).valid()).isFalse();
        assertThat(new QaAnswer(Status.sources, Reason.ok, Intent.mixed, now, List.of(ref)).valid()).isFalse();
    }
}
