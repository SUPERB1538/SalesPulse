// Generated from Java OpenAPI. Run pnpm api:generate to update.
export interface paths {
    "/actuator": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** Actuator root web endpoint */
        get: operations["links"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/actuator/health": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** Actuator web endpoint 'health' */
        get: operations["health"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/access/records": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 列出当前账户可见的示例记录 */
        get: operations["visibleRecords"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/access/records/{id}": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 查询一条可见的示例记录 */
        get: operations["visibleRecord"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/auth/identity": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 获取当前登录身份 */
        get: operations["currentIdentity"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/auth/me": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 读取当前业务账户和有效组织归属 */
        get: operations["currentAccount"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/feedback": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 读取最近 50 条可见的正式反馈 */
        get: operations["recentFeedback"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/feedback/{id}/revisions": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 按版本倒序读取反馈修订历史 */
        get: operations["feedbackHistory"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/feedback/{id}/revisions/{revision}/evidence": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 核验检索命中的当前版本及阅读权限 */
        get: operations["feedbackEvidence"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/feedback/{id}/revisions/{version}/revise": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        put?: never;
        /** 本人根据最新版本追加更正 */
        post: operations["reviseFeedback"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/feedback/drafts": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 本人可选客户引用及最近 20 份草稿 */
        get: operations["listFeedbackDrafts"];
        put?: never;
        /** 保存私人草稿，编辑时传入草稿 ID 和原版本号 */
        post: operations["saveFeedbackDraft"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/feedback/drafts/{id}": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 读取本人最新草稿 */
        get: operations["getFeedbackDraft"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/feedback/drafts/{id}/versions/{version}/publish": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        put?: never;
        /** 本人确认并发布当前草稿 */
        post: operations["publishFeedback"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/feedback/drafts/{id}/versions/{version}/suggestions": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        put?: never;
        /** 为本人当前草稿生成待确认建议，只记录来源，不发布 */
        post: operations["suggestFeedback"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/feedback/indexed": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 分页读取当前可检索的反馈标识和版本，每页最多 50 条 */
        get: operations["indexedFeedback"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/knowledge-bases": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 列出当前账户可访问的部门知识库 */
        get: operations["knowledgeBases"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/knowledge-bases/{baseId}/documents": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 列出可见文档的最新上传版本，每页最多 50 条 */
        get: operations["knowledgeDocuments"];
        put?: never;
        /** 上传至隔离区并登记首版 */
        post: operations["createDocument"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/knowledge-bases/{baseId}/documents/{documentId}/versions": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 倒序列出文档版本，每页最多 50 条 */
        get: operations["documentVersions"];
        put?: never;
        /** 为已有文档追加不可变版本 */
        post: operations["appendDocumentVersion"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/knowledge-bases/{baseId}/documents/{documentId}/versions/{version}/chunks/{ordinal}": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 重新验证权限和发布状态并读取引用 */
        get: operations["resolvePassage"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/knowledge-bases/{baseId}/documents/{documentId}/versions/{version}/download": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 下载获准的当前发布版原件 */
        get: operations["downloadDocument"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/knowledge-bases/{baseId}/documents/{documentId}/versions/{version}/release": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        put?: never;
        /** 提交复核、通过、拒绝、发布或撤回指定版本 */
        post: operations["changeRelease"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/knowledge-bases/{baseId}/documents/{documentId}/versions/{version}/review": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 指定复核人预览待审版本，每页最多 50 块 */
        get: operations["reviewPassages"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/knowledge-bases/{baseId}/published": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 列出可检索的当前生效版本，每页最多 50 条 */
        get: operations["publishedVersions"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/me/scope": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 当前反馈范围及获准绑定的部门知识库 */
        get: operations["qaScope"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/qa/threads": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 本人最近 20 个会话，下一页传入上页末尾 ID */
        get: operations["listQaThreads"];
        put?: never;
        /** 创建私人会话，继承仍有效的上次绑定 */
        post: operations["createQaThread"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/qa/threads/{id}": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 重新核验会话绑定与当前授权 */
        get: operations["getQaThread"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/qa/threads/{id}/bindings": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        /** 更换会话绑定，传空列表清空范围 */
        put: operations["bindQaThread"];
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/qa/threads/{id}/messages": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        get?: never;
        put?: never;
        /**
         * 按当前绑定提问，返回经复核的引用与回答事件
         * @description POST SSE。qa.scope 后返回 qa.citation、qa.delta 或 qa.refusal，异常时返回 qa.scope_changed 或 system.degraded，正常连接以 qa.done 结束。
         */
        post: operations["streamQaAnswer"];
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
    "/api/v1/system/health": {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        /** 检查 Java 与 AI 服务就绪状态 */
        get: operations["systemHealth"];
        put?: never;
        post?: never;
        delete?: never;
        options?: never;
        head?: never;
        patch?: never;
        trace?: never;
    };
}
export type webhooks = Record<string, never>;
export interface components {
    schemas: {
        AccountProfile: {
            /** Format: uuid */
            accountId: string;
            department: string;
            /** Format: uuid */
            departmentId: string;
            displayName: string;
            /**
             * Format: uuid
             * @description 无有效直属主管时省略
             */
            managerAccountId?: string;
            organization: string;
            roles: string[];
            /** @description 当前数据范围，未授权时省略 */
            scopeCode?: string;
            team: string;
            /** Format: uuid */
            teamId: string;
            /** Format: uuid */
            tenantId: string;
        };
        Bindings: {
            baseIds: string[];
            /** Format: int32 */
            baseVersion: number;
        };
        Command: {
            /** @enum {string} */
            action: "SUBMIT" | "APPROVE" | "REJECT" | "PUBLISH" | "WITHDRAW";
            /** Format: date-time */
            validUntil?: string;
        };
        Confirmation: {
            confirmed: boolean;
            /** @enum {string} */
            customerStage?: "LEAD" | "NEEDS_CONFIRMED" | "SOLUTION" | "PROPOSAL" | "APPLICATION" | "WON" | "LOST" | "ON_HOLD";
            /** @enum {string} */
            intentLevel?: "A" | "B" | "C" | "D";
            /** Format: date-time */
            nextActionDueAt?: string;
            /** @enum {string} */
            objectionCode?: "PRICE" | "COVERAGE" | "EXCLUSION" | "TRUST" | "UNDERWRITING" | "SERVICE" | "COMPETITOR" | "OTHER";
            suggestedNextAction?: string;
            /** Format: uuid */
            suggestionId?: string;
            summary: string;
        };
        Detail: {
            detail: string;
            /** Format: uuid */
            id: string;
            owner: string;
            title: string;
        };
        DraftInput: {
            /** Format: int32 */
            baseVersion?: number;
            customerRef?: string;
            /** Format: uuid */
            draftId?: string;
            nextAction?: string;
            /** @enum {string} */
            productCode?: "CI" | "MEDICAL" | "LIFE" | "ACCIDENT";
            rawMessage: string;
        };
        DraftSummary: {
            customerRef?: string;
            /** Format: uuid */
            draftId: string;
            preview: string;
            /** Format: date-time */
            savedAt: string;
            /** Format: int32 */
            version: number;
        };
        DraftWorkspace: {
            customerRefs: string[];
            recent: components["schemas"]["DraftSummary"][];
        };
        FeedbackDraft: {
            customerRef?: string;
            /** Format: uuid */
            draftId: string;
            nextAction?: string;
            /** @enum {string} */
            productCode?: "CI" | "MEDICAL" | "LIFE" | "ACCIDENT";
            rawMessage: string;
            /** Format: date-time */
            savedAt: string;
            /** Format: int32 */
            version: number;
        };
        FeedbackRef: {
            /** Format: uuid */
            id: string;
            /** Format: int32 */
            revision: number;
        };
        FeedbackSuggestion: {
            /** @enum {string} */
            customerStage?: "LEAD" | "NEEDS_CONFIRMED" | "SOLUTION" | "PROPOSAL" | "APPLICATION" | "WON" | "LOST" | "ON_HOLD";
            dueText?: string;
            /** @enum {string} */
            intentLevel?: "A" | "B" | "C" | "D";
            modelVersion?: string;
            /** Format: date-time */
            nextActionDueAt?: string;
            /** @enum {string} */
            objectionCode?: "PRICE" | "COVERAGE" | "EXCLUSION" | "TRUST" | "UNDERWRITING" | "SERVICE" | "COMPETITOR" | "OTHER";
            /** @enum {string} */
            provider: "rules" | "model";
            ruleVersion: string;
            suggestedNextAction?: string;
            /** Format: uuid */
            suggestionId?: string;
            summary: string;
            uncertainFields: ("customerStage" | "intentLevel" | "objectionCode" | "summary" | "suggestedNextAction" | "nextActionDueAt")[];
        };
        Identity: {
            issuer: string;
            subject: string;
        };
        Library: {
            canUpload: boolean;
            classification: string;
            /** Format: uuid */
            departmentId: string;
            /** Format: uuid */
            id: string;
            name: string;
        };
        Link: {
            href?: string;
            templated?: boolean;
        };
        NewThread: {
            title: string;
        };
        Passage: {
            body?: string;
            chunkId?: string;
            /** Format: int32 */
            endOffset?: number;
            /** Format: int32 */
            firstParagraph?: number;
            /** Format: int32 */
            lastParagraph?: number;
            /** Format: int32 */
            page?: number;
            /** Format: int32 */
            startOffset?: number;
        };
        Probe: {
            /** Format: int64 */
            latencyMs: number;
            /** @enum {string} */
            status: "UP" | "DOWN" | "UNREACHABLE";
        };
        Publication: {
            /** Format: uuid */
            documentId?: string;
            filename?: string;
            /** Format: date-time */
            validFrom?: string;
            /** Format: date-time */
            validUntil?: string;
            /** Format: int32 */
            version?: number;
        };
        PublishedFeedback: {
            canRevise: boolean;
            /** Format: date-time */
            confirmedAt: string;
            customerRef?: string;
            /** @enum {string} */
            customerStage?: "LEAD" | "NEEDS_CONFIRMED" | "SOLUTION" | "PROPOSAL" | "APPLICATION" | "WON" | "LOST" | "ON_HOLD";
            /** Format: uuid */
            id: string;
            /** Format: date-time */
            indexedAt?: string;
            /** @enum {string} */
            indexState: "PENDING" | "INDEXING" | "RETRYING" | "READY" | "FAILED" | "SUPERSEDED";
            /** @enum {string} */
            intentLevel?: "A" | "B" | "C" | "D";
            /** Format: date-time */
            nextActionDueAt?: string;
            /** @enum {string} */
            objectionCode?: "PRICE" | "COVERAGE" | "EXCLUSION" | "TRUST" | "UNDERWRITING" | "SERVICE" | "COMPETITOR" | "OTHER";
            owner: string;
            /** @enum {string} */
            productCode?: "CI" | "MEDICAL" | "LIFE" | "ACCIDENT";
            rawMessage: string;
            /** Format: int32 */
            revision: number;
            suggestedNextAction?: string;
            summary: string;
        };
        QaLibrary: {
            /** Format: uuid */
            id: string;
            name: string;
            /** Format: int64 */
            publishedCount: number;
        };
        QaMessage: {
            question: string;
            /** Format: int32 */
            version: number;
        };
        QaScope: {
            /** Format: date-time */
            checkedAt: string;
            libraries: components["schemas"]["QaLibrary"][];
            scopeCode?: string;
        };
        QaSummary: {
            /** Format: date-time */
            createdAt: string;
            /** Format: uuid */
            id: string;
            title: string;
        };
        QaThread: {
            baseIds: string[];
            /** Format: uuid */
            id: string;
            scope: components["schemas"]["QaScope"];
            scopeChanged: boolean;
            title: string;
            /** Format: int32 */
            version: number;
        };
        Summary: {
            /** Format: uuid */
            id: string;
            owner: string;
            title: string;
        };
        SystemHealth: {
            ai: components["schemas"]["Probe"];
            api: components["schemas"]["Probe"];
        };
        Version: {
            canDownload: boolean;
            canManage: boolean;
            canReview: boolean;
            /** Format: uuid */
            documentId: string;
            filename: string;
            mediaType: string;
            /** Format: int32 */
            publishedVersion?: number;
            releaseState: string;
            searchState: string;
            sha256: string;
            /** Format: int64 */
            sizeBytes: number;
            state: string;
            /** Format: date-time */
            uploadedAt: string;
            vectorState: string;
            /** Format: int32 */
            version: number;
        };
    };
    responses: never;
    parameters: never;
    requestBodies: never;
    headers: never;
    pathItems: never;
}
export type $defs = Record<string, never>;
export interface operations {
    links: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": {
                        [key: string]: {
                            [key: string]: components["schemas"]["Link"];
                        };
                    };
                    "application/vnd.spring-boot.actuator.v2+json": {
                        [key: string]: {
                            [key: string]: components["schemas"]["Link"];
                        };
                    };
                    "application/vnd.spring-boot.actuator.v3+json": {
                        [key: string]: {
                            [key: string]: components["schemas"]["Link"];
                        };
                    };
                };
            };
        };
    };
    health: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": Record<string, never>;
                    "application/vnd.spring-boot.actuator.v2+json": Record<string, never>;
                    "application/vnd.spring-boot.actuator.v3+json": Record<string, never>;
                };
            };
        };
    };
    visibleRecords: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description 可见记录 */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["Summary"][];
                };
            };
            /** @description 访问令牌缺失或无效 */
            401: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 无有效业务账户或团队归属 */
            403: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    visibleRecord: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: string;
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description 可见记录详情 */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["Detail"];
                };
            };
            /** @description 访问令牌缺失或无效 */
            401: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 无有效业务账户或团队归属 */
            403: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 记录不存在或不可见 */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    currentIdentity: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description 已验证的签发者和主体标识 */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Identity"];
                };
            };
            /** @description 访问令牌缺失或无效 */
            401: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    currentAccount: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description 当前业务账户 */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["AccountProfile"];
                };
            };
            /** @description 访问令牌缺失或无效 */
            401: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 无有效业务账户或团队归属 */
            403: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    recentFeedback: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["PublishedFeedback"][];
                };
            };
        };
    };
    feedbackHistory: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: string;
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["PublishedFeedback"][];
                };
            };
        };
    };
    feedbackEvidence: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: string;
                revision: number;
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["PublishedFeedback"];
                };
            };
        };
    };
    reviseFeedback: {
        parameters: {
            query?: never;
            header: {
                "Idempotency-Key": string;
            };
            path: {
                id: string;
                version: number;
            };
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["Confirmation"];
            };
        };
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["PublishedFeedback"];
                };
            };
        };
    };
    listFeedbackDrafts: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["DraftWorkspace"];
                };
            };
        };
    };
    saveFeedbackDraft: {
        parameters: {
            query?: never;
            header: {
                "Idempotency-Key": string;
            };
            path?: never;
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["DraftInput"];
            };
        };
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["FeedbackDraft"];
                };
            };
        };
    };
    getFeedbackDraft: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: string;
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["FeedbackDraft"];
                };
            };
        };
    };
    publishFeedback: {
        parameters: {
            query?: never;
            header: {
                "Idempotency-Key": string;
            };
            path: {
                id: string;
                version: number;
            };
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["Confirmation"];
            };
        };
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["PublishedFeedback"];
                };
            };
        };
    };
    suggestFeedback: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: string;
                version: number;
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["FeedbackSuggestion"];
                };
            };
        };
    };
    indexedFeedback: {
        parameters: {
            query?: {
                after?: string;
            };
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["FeedbackRef"][];
                };
            };
        };
    };
    knowledgeBases: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description 可见条目 */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Library"][];
                };
            };
            /** @description 令牌缺失或无效 */
            401: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 账户或操作未授权 */
            403: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 资源不存在或不可见 */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    knowledgeDocuments: {
        parameters: {
            query?: {
                after?: string;
            };
            header?: never;
            path: {
                baseId: string;
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description 可见条目 */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Version"][];
                };
            };
            /** @description 令牌缺失或无效 */
            401: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 账户或操作未授权 */
            403: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 资源不存在或不可见 */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    createDocument: {
        parameters: {
            query?: never;
            header: {
                "Idempotency-Key": string;
            };
            path: {
                baseId: string;
            };
            cookie?: never;
        };
        requestBody?: {
            content: {
                "multipart/form-data": {
                    /** Format: binary */
                    file: Blob;
                };
            };
        };
        responses: {
            /** @description 已登记 */
            201: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Version"];
                };
            };
            /** @description 文件名、文件或幂等键无效 */
            400: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 令牌缺失或无效 */
            401: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 账户或操作未授权 */
            403: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 资源不存在或不可见 */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 幂等键冲突 */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 文件过大 */
            413: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 文件类型不支持 */
            415: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 隔离存储不可用 */
            503: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    documentVersions: {
        parameters: {
            query?: {
                before?: number;
            };
            header?: never;
            path: {
                baseId: string;
                documentId: string;
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description 可见条目 */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Version"][];
                };
            };
            /** @description 令牌缺失或无效 */
            401: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 账户或操作未授权 */
            403: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 资源不存在或不可见 */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    appendDocumentVersion: {
        parameters: {
            query?: never;
            header: {
                "Idempotency-Key": string;
            };
            path: {
                baseId: string;
                documentId: string;
            };
            cookie?: never;
        };
        requestBody?: {
            content: {
                "multipart/form-data": {
                    /** Format: binary */
                    file: Blob;
                };
            };
        };
        responses: {
            /** @description 已登记 */
            201: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["Version"];
                };
            };
            /** @description 文件名、文件或幂等键无效 */
            400: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 令牌缺失或无效 */
            401: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 账户或操作未授权 */
            403: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 资源不存在或不可见 */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 幂等键冲突 */
            409: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 文件过大 */
            413: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 文件类型不支持 */
            415: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 隔离存储不可用 */
            503: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    resolvePassage: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                baseId: string;
                documentId: string;
                ordinal: number;
                version: number;
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["Passage"];
                };
            };
        };
    };
    downloadDocument: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                baseId: string;
                documentId: string;
                version: number;
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description 原件附件 */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/octet-stream": Blob;
                };
            };
            /** @description 原件不可用或不可见 */
            404: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
            /** @description 存储或完整性检查失败 */
            503: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    changeRelease: {
        parameters: {
            query?: never;
            header: {
                "Idempotency-Key": string;
            };
            path: {
                baseId: string;
                documentId: string;
                version: number;
            };
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["Command"];
            };
        };
        responses: {
            /** @description No Content */
            204: {
                headers: {
                    [name: string]: unknown;
                };
                content?: never;
            };
        };
    };
    reviewPassages: {
        parameters: {
            query?: {
                after?: number;
            };
            header?: never;
            path: {
                baseId: string;
                documentId: string;
                version: number;
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["Passage"][];
                };
            };
        };
    };
    publishedVersions: {
        parameters: {
            query?: {
                after?: string;
            };
            header?: never;
            path: {
                baseId: string;
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["Publication"][];
                };
            };
        };
    };
    qaScope: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["QaScope"];
                };
            };
        };
    };
    listQaThreads: {
        parameters: {
            query?: {
                before?: string;
            };
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["QaSummary"][];
                };
            };
        };
    };
    createQaThread: {
        parameters: {
            query?: never;
            header: {
                "Idempotency-Key": string;
            };
            path?: never;
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["NewThread"];
            };
        };
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["QaThread"];
                };
            };
        };
    };
    getQaThread: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: string;
            };
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["QaThread"];
                };
            };
        };
    };
    bindQaThread: {
        parameters: {
            query?: never;
            header: {
                "Idempotency-Key": string;
            };
            path: {
                id: string;
            };
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["Bindings"];
            };
        };
        responses: {
            /** @description OK */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "*/*": components["schemas"]["QaThread"];
                };
            };
        };
    };
    streamQaAnswer: {
        parameters: {
            query?: never;
            header?: never;
            path: {
                id: string;
            };
            cookie?: never;
        };
        requestBody: {
            content: {
                "application/json": components["schemas"]["QaMessage"];
            };
        };
        responses: {
            /** @description UTF-8 SSE 事件流 */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "text/event-stream": string;
                };
            };
        };
    };
    systemHealth: {
        parameters: {
            query?: never;
            header?: never;
            path?: never;
            cookie?: never;
        };
        requestBody?: never;
        responses: {
            /** @description 两个服务均已就绪 */
            200: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["SystemHealth"];
                };
            };
            /** @description 至少一个服务未就绪，保留各自的检查结果 */
            503: {
                headers: {
                    [name: string]: unknown;
                };
                content: {
                    "application/json": components["schemas"]["SystemHealth"];
                };
            };
        };
    };
}
