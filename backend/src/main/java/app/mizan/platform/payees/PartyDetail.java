package app.mizan.platform.payees;

import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** A party with its settings (incl. {@code payables}) and, with {@code include=bankAccounts}, its bank accounts. */
public record PartyDetail(
        UUID id,
        String kind,
        String code,
        String nameEn,
        String nameAr,
        String taxId,
        String email,
        String phone,
        UUID userId,
        UUID managerUserId,
        boolean active,
        JsonNode settings,
        List<BankAccountDto> bankAccounts,
        int version) {
}
