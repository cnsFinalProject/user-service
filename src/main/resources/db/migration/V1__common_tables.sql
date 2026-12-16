-- =====================================================================================================
-- 바로바로(Borrow) DB v1.4.2 · 공통 표 (Flyway V1)
--   공통 모듈(outbox 발행 · 중복 수신 막기 · ShedLock)이 쓰는 표. 기준 파일은 common 저장소 common-messaging/sql/에 있고,
--   공통 모듈을 쓰는 서비스는 자기 db/migration에 그대로 복사한다. 서비스 표는 V2부터. 스키마는 Flyway 설정이 정한다.
--   DB 담당의 원본 스키마에서 자동 생성한다. 구조를 바꿀 때는 DB 담당에게 요청한다(직접 고치지 않는다).
-- =====================================================================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------------------------------------------------------
-- tb_otbx_evt_t · 아웃박스이벤트거래
--   보낼 이벤트. 업무 데이터와 같은 트랜잭션으로 저장하고, 발행기(common OutboxRelay)가 sn 순서로 Kafka에
--   보낸다. 공통 표라 모든 스키마에서 같은 모양 (common V1__common_tables.sql)
--
-- 열 설명
--   sn           순번. 발행기가 이 순서로 보낸다
--   evt_id       이벤트 ID (UUID). Kafka 헤더 eventId로 실어 받는 쪽이 중복 처리를 거른다
--   aggr_sn      대상 ID. Kafka 키로 쓴다(같은 키는 보낸 순서대로 받는다). 계약 이벤트는 계약 ID, 회원
--                이벤트는 회원 ID
--   evt_type_cd  이벤트 이름 = Kafka 토픽 이름 (API 명세 이벤트 탭, 예: disburse-requested ·
--                transfer-result · user-logged-out). 서비스별 목록은 API 명세에 있다
--   telgm_cn     이벤트 내용 (API 명세 이벤트 탭의 내용 칸 JSON)
--   trc_id       요청 추적 번호(X-Trace-Id). 발행할 때 Kafka 헤더에 싣는다
--   rtry_cnt     Kafka 발행 재시도 횟수. 실패하면 1 늘리고 다음 차례에 다시 보낸다
--   last_err_cn  마지막 발행 실패 사유. 성공하면 그대로 둔다
--   stts_cd      PENDING / PUBLISHED
--   pstg_dt      Kafka 발행 시각
-- -----------------------------------------------------------------------------------------------------
CREATE TABLE tb_otbx_evt_t (
  sn           BIGINT        NOT NULL  AUTO_INCREMENT                 COMMENT '일련번호',
  evt_id       CHAR(36)      NOT NULL                                 COMMENT '이벤트아이디',
  aggr_sn      BIGINT        NOT NULL                                 COMMENT '집합체일련번호',
  evt_type_cd  VARCHAR(50)   NOT NULL                                 COMMENT '이벤트유형코드',
  telgm_cn     JSON          NOT NULL                                 COMMENT '전문내용',
  trc_id       VARCHAR(64)   NULL                                     COMMENT '추적아이디',
  rtry_cnt     INT           NOT NULL  DEFAULT 0                      COMMENT '재시도수',
  last_err_cn  VARCHAR(500)  NULL                                     COMMENT '최종오류내용',
  stts_cd      VARCHAR(20)   NOT NULL  DEFAULT 'PENDING'              COMMENT '상태코드',
  crt_dt       DATETIME(3)   NOT NULL  DEFAULT CURRENT_TIMESTAMP(3)   COMMENT '생성일시',
  pstg_dt      DATETIME(3)   NULL                                     COMMENT '게시일시',
  mdfcn_dt     DATETIME(3)   NOT NULL  DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
      COMMENT '수정일시',

  -- 키
  PRIMARY KEY (sn),
  UNIQUE KEY uk_otbx_evt_evt_id (evt_id),

  -- 규칙 (CHECK)
  CONSTRAINT ck_otbx_evt_stts_cd CHECK (stts_cd IN ('PENDING', 'PUBLISHED')),

  -- 조회용 인덱스
  KEY ix_otbx_evt_stts_cd_sn (stts_cd, sn)
) ENGINE=InnoDB COMMENT='아웃박스이벤트거래';

-- -----------------------------------------------------------------------------------------------------
-- tb_prcs_evt_l · 처리이벤트이력
--   같은 이벤트를 두 번 처리하지 않기 위한 기록. 업무 처리와 같은 트랜잭션에서 INSERT IGNORE로 넣고, 업무가 롤백되면 이
--   줄도 사라진다. 공통 표라 모든 스키마에서 같은 모양 (common V1__common_tables.sql)
--
-- 열 설명
--   evt_id       처리한 이벤트 ID (Kafka 헤더 eventId)
--   evt_type_cd  처리한 이벤트 이름 (Kafka 토픽 이름). 문제가 생겼을 때 어떤 소식이었는지 본다
--   prcs_dt      처리 시각
-- -----------------------------------------------------------------------------------------------------
CREATE TABLE tb_prcs_evt_l (
  evt_id       CHAR(36)     NOT NULL                                 COMMENT '이벤트아이디',
  evt_type_cd  VARCHAR(50)  NOT NULL                                 COMMENT '이벤트유형코드',
  prcs_dt      DATETIME(3)  NOT NULL                                 COMMENT '처리일시',
  crt_dt       DATETIME(3)  NOT NULL  DEFAULT CURRENT_TIMESTAMP(3)   COMMENT '생성일시',

  -- 키
  PRIMARY KEY (evt_id)
) ENGINE=InnoDB COMMENT='처리이벤트이력';

-- -----------------------------------------------------------------------------------------------------
-- shedlock · 예약작업잠금
--   여러 Pod 중 하나만 예약 작업(아웃박스 발행 · 기한 확인 등)을 하게 하는 잠금 (ShedLock, 12-14 공통 뼈대).
--   라이브러리 표라 데이터 표준 예외
--
-- 열 설명
--   name        잠금 이름 (예약 작업 이름). ShedLock 라이브러리가 정한 표 · 열 이름이라 데이터 표준 예외
--   lock_until  이 시각까지 다른 Pod는 같은 작업을 하지 않는다
--   locked_at   잠근 시각
--   locked_by   잠근 Pod 이름
-- -----------------------------------------------------------------------------------------------------
CREATE TABLE shedlock (
  name        VARCHAR(64)   NOT NULL                                 COMMENT '잠금명',
  lock_until  TIMESTAMP(3)  NOT NULL                                 COMMENT '잠금종료일시',
  locked_at   TIMESTAMP(3)  NOT NULL  DEFAULT CURRENT_TIMESTAMP(3)   COMMENT '잠금일시',
  locked_by   VARCHAR(255)  NOT NULL                                 COMMENT '잠금자명',

  -- 키
  PRIMARY KEY (name)
) ENGINE=InnoDB COMMENT='예약작업잠금';
