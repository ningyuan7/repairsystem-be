package com.gaofeng.repair;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gaofeng.auth.verification.*;
import com.gaofeng.common.exception.BusinessException;
import com.gaofeng.repair.access.api.dto.AccessDtos.MemberRegistrationRequest;
import com.gaofeng.repair.access.domain.*;
import com.gaofeng.repair.access.mapper.AccessMapper;
import com.gaofeng.repair.access.service.*;
import com.gaofeng.repair.common.*;
import com.gaofeng.user.domain.User;
import com.gaofeng.user.service.UserService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RepairRegistrationTest {
    AccessMapper mapper=mock(AccessMapper.class);
    RepairAccess access=mock(RepairAccess.class);
    AccessService members=mock(AccessService.class);
    UserService users=mock(UserService.class);
    PasswordEncoder passwords=mock(PasswordEncoder.class);
    VerificationService verification=mock(VerificationService.class);
    InvitationService service=new InvitationService(mapper,access,members,users,passwords,new JsonSupport(new ObjectMapper()),verification);
    MemberRegistrationRequest request=new MemberRegistrationRequest(" Store@Repair.Example ","123456"," 门店负责人 ","Registration3579!");

    Invitation eligible() {
        Invitation invitation=new Invitation();invitation.setId("pending");invitation.setEmail("store@repair.example");
        invitation.setInviterId(1L);invitation.setRole(Role.STORE_MANAGER);invitation.setStoreIds("[\"7\"]");
        invitation.setExpiresAt(Instant.now().plusSeconds(3600));
        when(mapper.pendingInvitationByEmail("store@repair.example")).thenReturn(invitation);
        when(mapper.lockPendingInvitationByEmail("store@repair.example")).thenReturn(invitation);
        when(members.validateStores(Role.STORE_MANAGER,List.of("7"))).thenReturn(List.of(7L));
        when(verification.verify(VerificationScene.REGISTER,"store@repair.example","123456"))
            .thenReturn(new VerificationCheckResult(VerificationCodeStatus.SUCCESS,0,5));
        when(passwords.encode(request.password())).thenReturn("hashed-password");
        when(users.createUser(any())).thenAnswer(call->{User user=call.getArgument(0);user.setId(42L);return user;});
        return invitation;
    }
    @Test void verifiedRegistrationUsesOnlyHeadquartersAssignedRoleAndStores() {
        eligible();
        assertThat(service.register(request).userId()).isEqualTo(42L);
        var account=org.mockito.ArgumentCaptor.forClass(User.class);verify(users).createUser(account.capture());
        assertThat(account.getValue().getEmail()).isEqualTo("store@repair.example");
        assertThat(account.getValue().getPasswordHash()).isEqualTo("hashed-password");
        var member=org.mockito.ArgumentCaptor.forClass(Member.class);verify(mapper).insertMember(member.capture());
        assertThat(member.getValue().getRole()).isEqualTo(Role.STORE_MANAGER);
        assertThat(member.getValue().getDisplayName()).isEqualTo("门店负责人");
        verify(mapper).addStore(42L,7L);verify(mapper).consumeInvitation("pending");
        verify(access).hq(1L);
    }
    @Test void unlistedEmailCannotRequestCodeOrRegister() {
        assertThatThrownBy(()->service.requireRegistrationEmail(request.email())).isInstanceOf(RepairException.class)
            .extracting("code").isEqualTo("REGISTRATION_NOT_ALLOWED");
        assertThatThrownBy(()->service.register(request)).isInstanceOf(RepairException.class);
        verifyNoInteractions(verification);verify(users,never()).createUser(any());
    }
    @Test void existingAccountIsNeverOverwritten() {
        when(users.findByEmail("store@repair.example")).thenReturn(Optional.of(User.builder().id(42L).build()));
        assertThatThrownBy(()->service.register(request)).isInstanceOf(RepairException.class)
            .extracting("code").isEqualTo("ACCOUNT_ALREADY_REGISTERED");
        verifyNoInteractions(verification,passwords);verify(users,never()).createUser(any());
    }
    @ParameterizedTest @EnumSource(value=VerificationCodeStatus.class,names={"NOT_FOUND","EXPIRED","MISMATCH","TOO_MANY_ATTEMPTS"})
    void emailProofFailureCreatesNoAccountOrPermission(VerificationCodeStatus status) {
        eligible();when(verification.verify(VerificationScene.REGISTER,"store@repair.example","123456"))
            .thenReturn(new VerificationCheckResult(status,1,5));
        assertThatThrownBy(()->service.register(request)).isInstanceOf(BusinessException.class);
        verify(users,never()).createUser(any());verify(mapper,never()).insertMember(any());verify(mapper,never()).consumeInvitation(any());
    }
    @Test void corruptedHeadquartersInvitationCannotGrantAdministrator() {
        eligible().setRole(Role.HQ_ADMIN);
        assertThatThrownBy(()->service.register(request)).isInstanceOf(RepairException.class);
        verifyNoInteractions(verification);verify(users,never()).createUser(any());
    }
    @Test void expiredOrConsumedAuthorizationCannotRegister() {
        Invitation invitation=eligible();invitation.setExpiresAt(Instant.now().minusSeconds(1));
        assertThatThrownBy(()->service.register(request)).isInstanceOf(RepairException.class);
        invitation.setExpiresAt(Instant.now().plusSeconds(3600));invitation.setConsumedAt(Instant.now());
        assertThatThrownBy(()->service.register(request)).isInstanceOf(RepairException.class);
        verifyNoInteractions(verification);verify(users,never()).createUser(any());
    }
    @Test void invalidStoreAuthorizationDoesNotSpendCode() {
        eligible();when(members.validateStores(Role.STORE_MANAGER,List.of("7"))).thenThrow(RepairException.forbidden());
        assertThatThrownBy(()->service.register(request)).isInstanceOf(RepairException.class);
        verifyNoInteractions(verification);verify(users,never()).createUser(any());
    }
    @Test void inactiveInviterCannotAuthorizeRegistrationOrCode() {
        eligible();doThrow(RepairException.forbidden()).when(access).hq(1L);
        assertThatThrownBy(()->service.requireRegistrationEmail(request.email())).isInstanceOf(RepairException.class);
        assertThatThrownBy(()->service.register(request)).isInstanceOf(RepairException.class);
        verifyNoInteractions(verification);verify(users,never()).createUser(any());
    }
    @Test void registrationPayloadCannotChooseOwnRoleOrStores() {
        assertThatThrownBy(()->new ObjectMapper().readValue("""
            {"email":"store@repair.example","code":"123456","displayName":"门店","password":"Registration3579!","role":"HQ_ADMIN","storeIds":["99"]}
            """,MemberRegistrationRequest.class)).isInstanceOf(com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException.class);
    }
}
