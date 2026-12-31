"""Feedback suggestions are ephemeral. This module has no persistence or publishing API."""

import re
import unicodedata
from datetime import datetime, timedelta, timezone
from typing import Literal

from pydantic import AwareDatetime, BaseModel, ConfigDict, Field, field_validator

SHANGHAI = timezone(timedelta(hours=8))


class StrictModel(BaseModel):
    model_config = ConfigDict(extra="forbid", hide_input_in_errors=True, strict=True)


class Note(StrictModel):
    rawMessage: str = Field(min_length=1, max_length=4000)
    nextAction: str | None = Field(default=None, min_length=1, max_length=500)
    savedAt: AwareDatetime

    @field_validator("rawMessage", "nextAction")
    @classmethod
    def meaningful(cls, value):
        if value is not None and not value.strip():
            raise ValueError("blank note")
        return value

    def sensitive(self) -> bool:
        text = unicodedata.normalize(
            "NFKC", self.rawMessage + "\n" + (self.nextAction or "")
        )
        return bool(
            re.search(
                r"(?:\d[\s-]*){11}|[\w.+-]+@[\w.-]+\.\w+|身份证|银行卡号|病历号", text
            )
        )


class Candidates(StrictModel):
    customerStage: (
        Literal[
            "LEAD",
            "NEEDS_CONFIRMED",
            "SOLUTION",
            "PROPOSAL",
            "APPLICATION",
            "WON",
            "LOST",
            "ON_HOLD",
        ]
        | None
    )
    intentLevel: Literal["A", "B", "C", "D"] | None
    objectionCode: (
        Literal[
            "PRICE",
            "COVERAGE",
            "EXCLUSION",
            "TRUST",
            "UNDERWRITING",
            "SERVICE",
            "COMPETITOR",
            "OTHER",
        ]
        | None
    )
    summary: str = Field(min_length=1, max_length=2000)
    suggestedNextAction: str | None = Field(min_length=1, max_length=500)

    @field_validator("summary", "suggestedNextAction")
    @classmethod
    def valid_text(cls, value):
        if value is not None and (not value.strip() or "\x00" in value):
            raise ValueError("invalid suggestion")
        return value


class Suggestion(Candidates):
    provider: Literal["rules", "model"]
    modelVersion: str | None
    ruleVersion: str
    dueText: str | None
    nextActionDueAt: AwareDatetime | None
    uncertainFields: list[str]


STAGES = {
    "LEAD": "初次接触|首次沟通",
    "NEEDS_CONFIRMED": "已确认需求|需求已确认",
    "SOLUTION": "已提供方案|已发送方案",
    "PROPOSAL": "已提交建议书|已发送建议书",
    "APPLICATION": "已提交投保申请|已递交申请",
    "WON": "已成交|已签单",
    "LOST": "已失单|明确拒绝投保",
    "ON_HOLD": "暂缓投保|暂停跟进",
}
INTENTS = {
    "A": "购买意向(?:较强|很强|强烈)|意向很高|明确想投保",
    "B": "意向一般|意向中等",
    "C": "意向较低|意向不高|意向较弱",
    "D": "意向待判断|意向不明",
}
OBJECTIONS = {
    "PRICE": "保费|价格|预算|太贵",
    "COVERAGE": "保障范围|保障额度|续保|赔付范围",
    "EXCLUSION": "免责|除外",
    "TRUST": "可信|信任|可靠性",
    "UNDERWRITING": "核保|健康告知",
    "SERVICE": "售后|服务",
    "COMPETITOR": "竞品|其他公司",
}
NEGATIVE = re.compile(r"不|没|未|并非|是否|可能|假如|如果|[?？]")
TIME = re.compile(
    r"(?:(?<!\d)\d{4}[-/年]\d{1,2}[-/月]\d{1,2}日?|今天|明天|后天|(?:本|下)?周[一二三四五六日天])"
    r"(?:\s*(?:上午|下午|晚上)?\s*\d{1,2}(?::|：)\d{2}|(?:上午|下午|晚上)?(?:\d{1,2}点(?:半)?)?)?前?"
)


def unique_match(clauses: list[str], patterns: dict[str, str]) -> str | None:
    matches = {
        code
        for code, pattern in patterns.items()
        if any(re.search(pattern, item) for item in clauses)
    }
    return next(iter(matches)) if len(matches) == 1 else None


def extract(note: Note) -> Candidates:
    clauses = [
        s.strip() for s in re.split(r"[，,。；;\n]", note.rawMessage) if s.strip()
    ]
    facts = [
        s
        for s in clauses
        if not NEGATIVE.search(s.replace("意向不高", "").replace("意向不明", ""))
    ]
    concerns = [s for s in facts if re.search("担心|顾虑|异议|质疑|太贵|担忧", s)]
    actions = [
        s
        for s in facts
        if re.search("回访|再联系|提供|发送|跟进|致电|面谈", s)
        and not re.search("已|完成|暂停|不再", s)
    ]
    action = note.nextAction or ("，".join(actions) or None)
    return Candidates(
        customerStage=unique_match(facts, STAGES),
        intentLevel=unique_match(facts, INTENTS),
        objectionCode=unique_match(concerns, OBJECTIONS),
        summary=note.rawMessage.strip().split("。")[0][:200].strip()
        or note.rawMessage.strip()[:200],
        suggestedNextAction=action if action and len(action) <= 500 else None,
    )


def due(note: Note, action: str | None) -> tuple[str | None, datetime | None]:
    # Never manufacture a clock time for a weekday or a deadline like "周五前".
    if not action:
        return None, None
    matches = TIME.findall(action)
    if not matches:
        return None, None
    label = "、".join(matches[:3])
    if len(matches) != 1:
        return label, None
    explicit = re.fullmatch(
        r"(\d{4}-\d{2}-\d{2}|今天|明天|后天)\s*(\d{1,2})[:：](\d{2})", label
    )
    if not explicit:
        return label, None
    day, hour, minute = explicit.groups()
    anchor = note.savedAt.astimezone(SHANGHAI)
    try:
        if day in ("今天", "明天", "后天"):
            date = anchor + timedelta(days=("今天", "明天", "后天").index(day))
        else:
            date = datetime.strptime(day, "%Y-%m-%d").replace(tzinfo=SHANGHAI)
        value = date.replace(
            hour=int(hour), minute=int(minute), second=0, microsecond=0
        )
    except (ValueError, OverflowError):
        return label, None
    return label, value if value >= anchor else None


def suggest(note: Note, values: Candidates, model: str | None = None) -> Suggestion:
    # Preserve an explicit user action. Neither a model nor a rule can set identity or visibility.
    action = note.nextAction or values.suggestedNextAction
    label, timestamp = due(note, action)
    data = values.model_dump()
    data["suggestedNextAction"] = action
    uncertain = [
        key
        for key, value in data.items()
        if value is None or key in ("intentLevel", "objectionCode")
    ]
    if not note.nextAction and action:
        uncertain.append("suggestedNextAction")
    if timestamp is None or not label or not label[0].isdigit():
        uncertain.append("nextActionDueAt")
    if model:
        uncertain.extend(["customerStage", "summary"])
    return Suggestion(
        **data,
        provider="model" if model else "rules",
        modelVersion=model,
        ruleVersion="feedback-v1",
        dueText=label,
        nextActionDueAt=timestamp,
        uncertainFields=list(dict.fromkeys(uncertain)),
    )
