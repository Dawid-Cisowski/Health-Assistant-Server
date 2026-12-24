package com.healthassistant.finance;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

interface CategorizationRuleRepository extends JpaRepository<CategorizationRule, Long> {

    List<CategorizationRule> findAllByOrderByPriorityAscIdAsc();
}
