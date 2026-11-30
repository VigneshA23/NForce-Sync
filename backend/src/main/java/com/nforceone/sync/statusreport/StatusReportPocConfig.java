package com.nforceone.sync.statusreport;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registers {@link StatusReportPocProperties}: the one bean that holds the STATUS_REPORT_POC_ENFORCED flag. */
@Configuration
@EnableConfigurationProperties(StatusReportPocProperties.class)
public class StatusReportPocConfig {
}
