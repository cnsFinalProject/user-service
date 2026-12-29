package com.br.user.client;

public interface KakaoOAuthClient {

    String fetchKakaoUserId(String authorizationCode, String redirectUri);
}
