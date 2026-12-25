package com.hospital.surgerymobile.security;

/**
 * 医护身份同一性判定（自审禁止/认领排他等共用）。
 * 优先按工号 staffId 比较；任一侧无工号时退回姓名比较（存量记录兼容，
 * 同名风险见上线阻断清单：正式应全量按工号）。
 */
public final class StaffIdentity {

    private StaffIdentity() {
    }

    public static boolean samePerson(String staffId, String trueName,
                                     String otherStaffId, String otherName) {
        if (staffId != null && !staffId.isBlank()
                && otherStaffId != null && !otherStaffId.isBlank()) {
            return staffId.equals(otherStaffId);
        }
        return trueName != null && !trueName.isBlank()
                && trueName.equals(otherName);
    }
}
