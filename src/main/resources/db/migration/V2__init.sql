-- =====================================================================================================
-- 바로바로(Borrow) DB v1.4.2 · user_db  (user 서비스)
--   회원 · 로그인 수단 · 약관 동의 · 연결 계좌 · 본인인증 (리프레시 토큰은 Valkey)
--   테이블 8개: tb_mbr_m, tb_mbr_crdnl_m, tb_trms_agre_l, tb_mbr_bacnt_m, tb_onslf_cert_l, tb_otbx_evt_t, tb_prcs_evt_l, shedlock
--
-- 읽는 법
--   * COMMENT는 논리명(한글 이름)이고, 뜻과 규칙은 테이블 머리말의 '열 설명'에 있다.
--   * 다른 서비스의 ID는 FK를 걸지 않고 값으로만 저장한다. 열 설명에 [→ 스키마.테이블.열] 로 적었다.
--   * 이름은 팀 데이터 표준을 따른다: 테이블 tb_<약어>_<m 기본 · d 상세 · t 거래 · l 이력>, 열은 표준 약어로 잇고 분류어(_dt _amt _sn _cd _yn …)로 끝난다.
--   * 테이블 COMMENT는 논리명 = 표준 단어 + 성질어(기본 · 상세 · 거래 · 이력). 예: tb_mbr_m 회원기본, tb_ctrt_stts_hstry_l 계약상태이력.
--   * 금액은 원 단위 BIGINT, 시각은 DATETIME(3) UTC, 율은 DECIMAL(5,2).
--   * DB 담당의 원본 스키마에서 자동 생성한다. 구조를 바꿀 때는 DB 담당에게 요청한다(직접 고치지 않는다).
-- =====================================================================================================

-- Flyway V2: 이 서비스의 표. 공통 표(tb_otbx_evt_t, tb_prcs_evt_l, shedlock)는 V1__common_tables.sql이 만든다

SET NAMES utf8mb4;

-- -----------------------------------------------------------------------------------------------------
-- tb_mbr_m · 회원기본
--   회원. 아이디 · 비밀번호 · 카카오 회원번호는 tb_mbr_crdnl_m에 둔다. PENDING이 7일을 넘기면 EXPIRED로
--   바꾸며 CI · 휴대폰 해시를 비우고 로그인 수단 행을 지워, 같은 사람 · 같은 아이디로 처음부터 다시 가입할 수 있게
--   한다(v1.3.3). 정리 작업이 늦어도 새 가입을 받는 트랜잭션이 기한 지난 PENDING을 먼저 만료시킨다. ACTIVE는
--   만료하지 않는다
--
-- 열 설명
--   rlnm          실명 (본인인증 결과). 인증 전에는 비움
--   brdt          생년월일. 성년 여부 확인용. 인증 전에는 비움
--   telno_enc     휴대폰 번호. 인증 전에는 비움 [암호화해 저장]
--   telno_hash    휴대폰 번호 검색용 해시
--   ci_hash       본인인증 연계정보(CI) 해시. 주민등록번호는 저장하지 않음. 같은 사람의 두 번째 가입을 막는 열쇠
--   stts_cd       PENDING (본인인증과 필수 약관까지 끝내 처음 저장한 가입 대기. 주계좌 · PIN 전.
--                 crt_dt부터 7일 동안만 유효) / ACTIVE / SUSPENDED / WITHDRAWN /
--                 EXPIRED (PENDING이 7일을 넘김. 가입 권한이 끝나고 아이디 · CI 점유를 푼다.
--                 v1.3.3, API v0.6.17). 가입 요청(API-USR-02, 30분)은 회원 행을 만들기 전
--                 단계라 이 표에 없다
--   pin_hash      송금·상환 PIN번호 해시 (일방향). 계좌 연결 때 정한다 (USR-08)
--   pin_fail_cnt  PIN 연속 실패 횟수. 맞히면 0
--   pin_lck_dt    5회 실패로 잠근 시각. 본인인증 후 재설정하면 비운다 (USR-09)
--   crt_dt        가입 시각. 본인인증 뒤 PENDING으로 처음 저장한 시각(API-USR-05)이고 PENDING 기한
--                 7일의 시작이다. 로그인 · 토큰 갱신 · 같은 CI로 다시 이어 가도 늘리지 않는다
--   whdwl_dt      탈퇴 시각. 파기 일정 계산의 기준
-- -----------------------------------------------------------------------------------------------------
CREATE TABLE tb_mbr_m (
  sn            BIGINT          NOT NULL  AUTO_INCREMENT                 COMMENT '일련번호',
  rlnm          VARCHAR(50)     NULL                                     COMMENT '실명',
  brdt          DATE            NULL                                     COMMENT '생년월일',
  telno_enc     VARBINARY(255)  NULL                                     COMMENT '전화번호암호문',
  telno_hash    CHAR(64)        NULL                                     COMMENT '전화번호해시',
  ci_hash       CHAR(64)        NULL                                     COMMENT '연계정보해시',
  stts_cd       VARCHAR(20)     NOT NULL  DEFAULT 'PENDING'              COMMENT '상태코드',
  pin_hash      VARCHAR(100)    NULL                                     COMMENT 'PIN해시',
  pin_fail_cnt  INT             NOT NULL  DEFAULT 0                      COMMENT 'PIN실패수',
  pin_lck_dt    DATETIME(3)     NULL                                     COMMENT 'PIN잠금일시',
  crt_dt        DATETIME(3)     NOT NULL  DEFAULT CURRENT_TIMESTAMP(3)   COMMENT '생성일시',
  mdfcn_dt      DATETIME(3)     NOT NULL  DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
      COMMENT '수정일시',
  whdwl_dt      DATETIME(3)     NULL                                     COMMENT '탈퇴일시',

  -- 키
  PRIMARY KEY (sn),
  UNIQUE KEY uk_mbr_telno_hash (telno_hash),
  UNIQUE KEY uk_mbr_ci_hash (ci_hash),

  -- 규칙 (CHECK)
  CONSTRAINT ck_mbr_expry CHECK (stts_cd <> 'EXPIRED' OR (ci_hash IS NULL AND telno_hash IS NULL)),
  CONSTRAINT ck_mbr_actvtn CHECK (stts_cd <> 'ACTIVE' OR (rlnm IS NOT NULL AND brdt IS NOT NULL AND telno_hash IS NOT NULL AND ci_hash IS NOT NULL)),
  CONSTRAINT ck_mbr_pin_fail CHECK (pin_fail_cnt BETWEEN 0 AND 5),
  CONSTRAINT ck_mbr_stts_cd CHECK (stts_cd IN ('PENDING', 'ACTIVE', 'SUSPENDED', 'WITHDRAWN', 'EXPIRED')),
  CONSTRAINT ck_mbr_whdwl CHECK ((stts_cd = 'WITHDRAWN') = (whdwl_dt IS NOT NULL)),

  -- 조회용 인덱스
  KEY ix_mbr_stts_cd_crt_dt (stts_cd, crt_dt)
) ENGINE=InnoDB COMMENT='회원기본';

-- -----------------------------------------------------------------------------------------------------
-- tb_mbr_crdnl_m · 회원인증수단기본
--   회원 로그인 수단. 한 회원이 자체 로그인과 카카오 연동을 하나씩 가질 수 있다. 가입 대기가 만료(EXPIRED)되면 그 회원의
--   행을 지워 아이디를 다시 쓸 수 있게 한다. 가입 요청 30분 동안의 아이디 예약과 비밀번호 해시는 회원 행을 만들기 전이라 여기
--   두지 않는다(v1.3.3)
--
-- 열 설명
--   mbr_sn        회원
--   cert_type_cd  LOCAL / KAKAO
--   lgn_id        LOCAL일 때 로그인 아이디
--   pswd_hash     LOCAL일 때 비밀번호 해시 (일방향)
--   offr_mbr_no   KAKAO일 때 카카오 회원번호
--   last_lgn_dt   마지막 로그인 시각
-- -----------------------------------------------------------------------------------------------------
CREATE TABLE tb_mbr_crdnl_m (
  sn            BIGINT        NOT NULL  AUTO_INCREMENT                 COMMENT '일련번호',
  mbr_sn        BIGINT        NOT NULL                                 COMMENT '회원일련번호',
  cert_type_cd  VARCHAR(10)   NOT NULL                                 COMMENT '인증유형코드',
  lgn_id        VARCHAR(50)   NULL                                     COMMENT '로그인아이디',
  pswd_hash     VARCHAR(100)  NULL                                     COMMENT '비밀번호해시',
  offr_mbr_no   VARCHAR(64)   NULL                                     COMMENT '제공자회원번호',
  last_lgn_dt   DATETIME(3)   NULL                                     COMMENT '최종로그인일시',
  crt_dt        DATETIME(3)   NOT NULL  DEFAULT CURRENT_TIMESTAMP(3)   COMMENT '생성일시',
  mdfcn_dt      DATETIME(3)   NOT NULL  DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
      COMMENT '수정일시',

  -- 키
  PRIMARY KEY (sn),
  UNIQUE KEY uk_mbr_crdnl_lgn_id (lgn_id),
  UNIQUE KEY uk_mbr_crdnl_cert_type_cd_offr_mbr_no (cert_type_cd, offr_mbr_no),
  UNIQUE KEY uk_mbr_crdnl_mbr_sn_cert_type_cd (mbr_sn, cert_type_cd),

  -- 참조 (같은 스키마 안의 FK)
  CONSTRAINT fk_mbr_crdnl_mbr_sn FOREIGN KEY (mbr_sn) REFERENCES tb_mbr_m (sn),

  -- 규칙 (CHECK)
  CONSTRAINT ck_mbr_crdnl_shp CHECK ((cert_type_cd = 'LOCAL' AND lgn_id IS NOT NULL AND pswd_hash IS NOT NULL AND offr_mbr_no IS NULL)
        OR (cert_type_cd = 'KAKAO' AND offr_mbr_no IS NOT NULL AND lgn_id IS NULL AND pswd_hash IS NULL))
) ENGINE=InnoDB COMMENT='회원인증수단기본';

-- -----------------------------------------------------------------------------------------------------
-- tb_trms_agre_l · 약관동의이력
--   약관 동의 이력. 추가만 한다. 현재 동의 여부는 가장 최근 행
--
-- 열 설명
--   mbr_sn    회원
--   trms_cd   SERVICE (서비스 이용) / PRIVACY (개인정보 수집·이용). ESIGN (전자서명 방식 동의.
--             v1.4: 가입 필수 약관 3개 중 세 번째, 12-15 user 담당 답 · API-USR-03 · 04)
--   trms_ver  약관 판
--   agre_yn   1 동의 / 0 철회·거부
--   agre_dt   동의 또는 철회 시각
-- -----------------------------------------------------------------------------------------------------
CREATE TABLE tb_trms_agre_l (
  sn        BIGINT       NOT NULL  AUTO_INCREMENT                 COMMENT '일련번호',
  mbr_sn    BIGINT       NOT NULL                                 COMMENT '회원일련번호',
  trms_cd   VARCHAR(30)  NOT NULL                                 COMMENT '약관코드',
  trms_ver  VARCHAR(20)  NOT NULL                                 COMMENT '약관버전',
  agre_yn   TINYINT(1)   NOT NULL                                 COMMENT '동의여부',
  agre_dt   DATETIME(3)  NOT NULL                                 COMMENT '동의일시',
  crt_dt    DATETIME(3)  NOT NULL  DEFAULT CURRENT_TIMESTAMP(3)   COMMENT '생성일시',

  -- 키
  PRIMARY KEY (sn),

  -- 참조 (같은 스키마 안의 FK)
  CONSTRAINT fk_trms_agre_mbr_sn FOREIGN KEY (mbr_sn) REFERENCES tb_mbr_m (sn),

  -- 규칙 (CHECK)
  CONSTRAINT ck_trms_agre_agre_yn CHECK (agre_yn IN (0, 1)),
  CONSTRAINT ck_trms_agre_trms_cd CHECK (trms_cd IN ('SERVICE', 'PRIVACY', 'ESIGN', 'OPENBANKING_INQUIRY', 'OPENBANKING_WITHDRAW')),

  -- 조회용 인덱스
  KEY ix_trms_agre_mbr_sn_trms_cd_agre_dt (mbr_sn, trms_cd, agre_dt)
) ENGINE=InnoDB COMMENT='약관동의이력';

-- -----------------------------------------------------------------------------------------------------
-- tb_mbr_bacnt_m · 회원계좌기본
--   회원 본인 명의 계좌. 모의 단계는 미리 넣어 둔 계좌 중 하나를 대표계좌로 고른다. 차용증 원문에는 계좌를 적지
--   않는다(12-07)
--
-- 열 설명
--   mbr_sn         회원
--   bank_cd        은행 코드 (숫자 3자리 글자, 금결원 bank_code_std. 예: 004 · 901). v1.4:
--                  정수에서 바꿈. 정수면 004가 4로 저장된다
--   bacnt_no_enc   계좌번호 [암호화해 저장]
--   bacnt_no_hash  계좌번호 검색용 해시
--   dpstr_nm       오픈뱅킹 실명조회로 확인한 예금주
--   idnty_dt       실명조회 완료 시각
--   fntc_utztn_no  핀테크이용번호(24자리). 이체 · 조회는 계좌번호 대신 이 번호로 한다. 모의 단계는 미리 넣은 계좌라
--                  비울 수 있고, 테스트베드를 붙일 때 발급받아 채운다 (F-USR-08-1 · F-TR-16)
--   rprs_yn        대표계좌 여부. 송금 · 받기 · 갚기는 대표계좌로만 한다 (F-USR-08-1). 바꾸기는 내
--                  정보에서만 (F-USR-11)
--   stts_cd        ACTIVE / REMOVED
--   rprs_key       생성 컬럼. 쓰고 있는 대표계좌면 회원 ID, 아니면 NULL. 유일 제약으로 회원당 대표계좌를 하나로
--                  막는다
-- -----------------------------------------------------------------------------------------------------
CREATE TABLE tb_mbr_bacnt_m (
  sn             BIGINT          NOT NULL  AUTO_INCREMENT                 COMMENT '일련번호',
  mbr_sn         BIGINT          NOT NULL                                 COMMENT '회원일련번호',
  bank_cd        CHAR(3)         NOT NULL                                 COMMENT '은행코드',
  bacnt_no_enc   VARBINARY(255)  NOT NULL                                 COMMENT '계좌번호암호문',
  bacnt_no_hash  CHAR(64)        NOT NULL                                 COMMENT '계좌번호해시',
  dpstr_nm       VARCHAR(50)     NOT NULL                                 COMMENT '예금주명',
  idnty_dt       DATETIME(3)     NOT NULL                                 COMMENT '확인일시',
  fntc_utztn_no  CHAR(24)        NULL                                     COMMENT '핀테크이용번호',
  rprs_yn        TINYINT(1)      NOT NULL  DEFAULT 0                      COMMENT '대표여부',
  stts_cd        VARCHAR(20)     NOT NULL  DEFAULT 'ACTIVE'               COMMENT '상태코드',
  rprs_key       BIGINT
      GENERATED ALWAYS AS (CASE WHEN rprs_yn = 1 AND stts_cd = 'ACTIVE' THEN mbr_sn END) STORED
      COMMENT '대표키',
  crt_dt         DATETIME(3)     NOT NULL  DEFAULT CURRENT_TIMESTAMP(3)   COMMENT '생성일시',
  mdfcn_dt       DATETIME(3)     NOT NULL  DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
      COMMENT '수정일시',

  -- 키
  PRIMARY KEY (sn),
  UNIQUE KEY uk_mbr_bacnt_bank_bacnt (mbr_sn, bank_cd, bacnt_no_hash),
  UNIQUE KEY uk_mbr_bacnt_rprs_key (rprs_key),
  UNIQUE KEY uk_mbr_bacnt_fntc_utztn_no (fntc_utztn_no),

  -- 참조 (같은 스키마 안의 FK)
  CONSTRAINT fk_mbr_bacnt_mbr_sn FOREIGN KEY (mbr_sn) REFERENCES tb_mbr_m (sn),

  -- 규칙 (CHECK)
  CONSTRAINT ck_mbr_bacnt_rprs_yn CHECK (rprs_yn IN (0, 1)),
  CONSTRAINT ck_mbr_bacnt_bank_cd CHECK (bank_cd REGEXP '^[0-9]{3}$'),
  CONSTRAINT ck_mbr_bacnt_stts_cd CHECK (stts_cd IN ('ACTIVE', 'REMOVED'))
) ENGINE=InnoDB COMMENT='회원계좌기본';

-- -----------------------------------------------------------------------------------------------------
-- tb_onslf_cert_l · 본인인증이력
--   본인인증 기록. 서명할 때의 인증도 여기에 남긴다
--
-- 열 설명
--   mbr_sn        회원
--   prps_cd       SIGNUP / SIGN / ACCOUNT_LINK / REMOTE_OPEN / FIND_LOGIN_ID
--                 / CHANGE_PHONE / RESET_PASSWORD / RESET_PIN (v1.3.1: API-
--                 USR-16 이름으로 맞춤)
--   offr_cd       본인인증 제공자. PORTONE (테스트 채널)
--   offr_dlng_id  제공자 쪽 거래 번호
--   rslt_cd       SUCCESS / FAIL
--   idnty_dt      인증 시각
-- -----------------------------------------------------------------------------------------------------
CREATE TABLE tb_onslf_cert_l (
  sn            BIGINT       NOT NULL  AUTO_INCREMENT                 COMMENT '일련번호',
  mbr_sn        BIGINT       NOT NULL                                 COMMENT '회원일련번호',
  prps_cd       VARCHAR(20)  NOT NULL                                 COMMENT '목적코드',
  offr_cd       VARCHAR(30)  NOT NULL                                 COMMENT '제공자코드',
  offr_dlng_id  VARCHAR(64)  NOT NULL                                 COMMENT '제공자거래아이디',
  rslt_cd       VARCHAR(20)  NOT NULL                                 COMMENT '결과코드',
  idnty_dt      DATETIME(3)  NOT NULL                                 COMMENT '확인일시',
  crt_dt        DATETIME(3)  NOT NULL  DEFAULT CURRENT_TIMESTAMP(3)   COMMENT '생성일시',

  -- 키
  PRIMARY KEY (sn),
  UNIQUE KEY uk_onslf_cert_offr_cd_offr_dlng_id (offr_cd, offr_dlng_id),

  -- 참조 (같은 스키마 안의 FK)
  CONSTRAINT fk_onslf_cert_mbr_sn FOREIGN KEY (mbr_sn) REFERENCES tb_mbr_m (sn),

  -- 규칙 (CHECK)
  CONSTRAINT ck_onslf_cert_prps_cd CHECK (prps_cd IN ('SIGNUP', 'SIGN', 'ACCOUNT_LINK', 'REMOTE_OPEN', 'FIND_LOGIN_ID', 'CHANGE_PHONE', 'RESET_PASSWORD', 'RESET_PIN')),
  CONSTRAINT ck_onslf_cert_rslt_cd CHECK (rslt_cd IN ('SUCCESS', 'FAIL')),

  -- 조회용 인덱스
  KEY ix_onslf_cert_mbr_sn_idnty_dt (mbr_sn, idnty_dt)
) ENGINE=InnoDB COMMENT='본인인증이력';
