CREATE TABLE agent_session (
 id CHAR(36) PRIMARY KEY,
 user_id BIGINT UNSIGNED NOT NULL,
 ticket_id BIGINT UNSIGNED,
 status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
 trace_id CHAR(36) NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 last_active_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 INDEX idx_agent_session_user_status(user_id, status),
 CHECK(status IN ('ACTIVE', 'AWAITING_DECISION', 'EXPIRED', 'CLOSED')),
 FOREIGN KEY(user_id) REFERENCES repair_members(user_id),
 FOREIGN KEY(ticket_id) REFERENCES repair_tickets(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE agent_message (
 id CHAR(36) PRIMARY KEY,
 session_id CHAR(36) NOT NULL,
 seq INT NOT NULL,
 role VARCHAR(16) NOT NULL,
 content TEXT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE(session_id, seq),
 CHECK(role IN ('USER', 'ASSISTANT', 'SYSTEM')),
 FOREIGN KEY(session_id) REFERENCES agent_session(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE agent_tool_call (
 id CHAR(36) PRIMARY KEY,
 session_id CHAR(36) NOT NULL,
 trace_id CHAR(36) NOT NULL,
 tool_name VARCHAR(64) NOT NULL,
 args_digest CHAR(64) NOT NULL,
 status VARCHAR(32) NOT NULL,
 duration_ms INT NOT NULL DEFAULT 0,
 result_bytes INT NOT NULL DEFAULT 0,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 INDEX idx_agent_tool_call_session(session_id, created_at),
 INDEX idx_agent_tool_call_trace(trace_id),
 FOREIGN KEY(session_id) REFERENCES agent_session(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE agent_proposal (
 id CHAR(36) PRIMARY KEY,
 session_id CHAR(36) NOT NULL,
 ticket_id BIGINT UNSIGNED NOT NULL,
 kind VARCHAR(32) NOT NULL,
 payload_json JSON NOT NULL,
 confidence VARCHAR(16) NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
 shadow BOOLEAN NOT NULL DEFAULT FALSE,
 expires_at DATETIME(3) NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 INDEX idx_agent_proposal_ticket_status(ticket_id, status),
 INDEX idx_agent_proposal_session(session_id, created_at),
 CHECK(kind IN ('REVIEW', 'DISPATCH', 'LOGISTICS_EXCEPTION', 'AFTER_SALES')),
 CHECK(confidence IN ('LOW', 'MEDIUM', 'HIGH')),
 CHECK(status IN ('PENDING', 'ACCEPTED', 'REJECTED', 'EXPIRED')),
 FOREIGN KEY(session_id) REFERENCES agent_session(id),
 FOREIGN KEY(ticket_id) REFERENCES repair_tickets(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE agent_decision (
 id CHAR(36) PRIMARY KEY,
 proposal_id CHAR(36) NOT NULL,
 decided_by BIGINT UNSIGNED NOT NULL,
 decision VARCHAR(16) NOT NULL,
 reason VARCHAR(500),
 decided_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 business_ref VARCHAR(128),
 UNIQUE(proposal_id),
 CHECK(decision IN ('ACCEPT', 'REJECT')),
 FOREIGN KEY(proposal_id) REFERENCES agent_proposal(id),
 FOREIGN KEY(decided_by) REFERENCES repair_members(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Python LangGraph 自建薄 Checkpointer 存储表（不改任何业务表）
CREATE TABLE agent_checkpoints (
 thread_id VARCHAR(128) NOT NULL,
 checkpoint_ns VARCHAR(128) NOT NULL DEFAULT '',
 checkpoint_id VARCHAR(128) NOT NULL,
 parent_checkpoint_id VARCHAR(128),
 checkpoint_type VARCHAR(64) NOT NULL DEFAULT 'json',
 checkpoint_blob MEDIUMBLOB NOT NULL,
 metadata_json JSON NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 expires_at DATETIME(3),
 PRIMARY KEY(thread_id, checkpoint_ns, checkpoint_id),
 INDEX idx_agent_checkpoints_expires(expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE agent_checkpoint_writes (
 thread_id VARCHAR(128) NOT NULL,
 checkpoint_ns VARCHAR(128) NOT NULL DEFAULT '',
 checkpoint_id VARCHAR(128) NOT NULL,
 task_id VARCHAR(128) NOT NULL,
 idx INT NOT NULL,
 channel VARCHAR(128) NOT NULL,
 value_type VARCHAR(64) NOT NULL DEFAULT 'json',
 value_blob MEDIUMBLOB NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(thread_id, checkpoint_ns, checkpoint_id, task_id, idx)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
