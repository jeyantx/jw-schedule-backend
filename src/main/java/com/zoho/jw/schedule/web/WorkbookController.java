package com.zoho.jw.schedule.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** {@code GET /workbook?issue=202701&lang=TL} — the weeks of one Meeting Workbook (members only). */
@RestController
public class WorkbookController
{
    private final WorkbookService workbooks;

    public WorkbookController(WorkbookService workbooks) { this.workbooks = workbooks; }

    @GetMapping("/workbook")
    public WorkbookService.Issue get(@RequestParam String issue, @RequestParam(defaultValue = "TL") String lang) throws Exception
    {
        return workbooks.get(issue, lang);
    }
}
