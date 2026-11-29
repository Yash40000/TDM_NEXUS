Feature: Consume Nexus-prepared connected banking data
  # Executable counterparts: api-regression.mjs and ui-regression.cjs.
  # This file is a readable specification; a Cucumber adapter is not included.

  Scenario: Hybrid request fills the source shortfall
    Given the fictional source has 30 active customers
    When I request 35 active customers using hybrid delivery
    Then the frozen plan contains 30 masked and 5 generated customers
    And each customer has 2 accounts, 1 card, 1 profile and 1 loan
    When I review the plan and hydrate QA
    Then all linked identities match across Core, Cards and Digital

  Scenario: Safe transfer and replay
    Given a hydrated active checking account with sufficient funds
    When I transfer 25 dollars to its savings account
    Then checking decreases by 25 and savings increases by 25
    And the combined balance is unchanged
    When I repeat the identical request ID and payload
    Then no second debit or ledger transaction is created

  Scenario Outline: Guarded banking transactions
    Given a generated checking account for <data scenario>
    When I submit <operation>
    Then the bank returns <outcome>
    Examples:
      | data scenario   | operation                     | outcome             |
      | ZERO_BALANCE    | withdrawal of 1               | insufficient funds  |
      | BLOCKED_ACCOUNT | withdrawal of 1               | frozen account      |
      | BOUNDARY        | withdrawal of full balance    | zero final balance  |
      | STANDARD        | withdrawal of negative amount | invalid request     |

  Scenario: Obfuscation preserves application consistency
    Given a masked source customer and related bank records
    Then customer first and last names compose the masked full name
    And card holder and digital display name equal that full name
    And the profile uses the masked customer email and address
    And source records and account balances remain unchanged
