package com.launchcheck.web;

import com.launchcheck.model.BusinessInput;
import com.launchcheck.model.EndpointTarget;
import com.launchcheck.model.TestRun;
import com.launchcheck.service.ReportStore;
import com.launchcheck.service.TestPipelineService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;

@Controller
public class TestController {

    private final TestPipelineService pipelineService;
    private final ReportStore reportStore;

    public TestController(TestPipelineService pipelineService, ReportStore reportStore) {
        this.pipelineService = pipelineService;
        this.reportStore = reportStore;
    }

    @GetMapping("/")
    public String index(Model model) {
        if (!model.containsAttribute("form")) {
            model.addAttribute("form", RunForm.defaultForm());
        }
        model.addAttribute("recentRuns", reportStore.findAll());
        return "index";
    }

    @PostMapping("/run")
    public String run(@ModelAttribute("form") RunForm form, Model model) {
        try {
            List<EndpointTarget> manualOverrides = new ArrayList<>();
            if (form.getEndpoints() != null) {
                for (EndpointRow row : form.getEndpoints()) {
                    if (row != null && row.getPath() != null && !row.getPath().isBlank()) {
                        manualOverrides.add(new EndpointTarget(
                                row.getMethod(),
                                row.getPath(),
                                row.getBody(),
                                row.getWeight()
                        ));
                    }
                }
            }

            BusinessInput input = new BusinessInput(
                    form.getBaseUrl(),
                    form.getRegisteredUsers(),
                    form.getPeakPercent(),
                    manualOverrides,
                    form.getSourcePath()
            );

            TestRun run = pipelineService.run(input);
            return "redirect:/report/" + run.id();
        } catch (IllegalArgumentException ex) {
            model.addAttribute("error", ex.getMessage());
            model.addAttribute("form", form);
            model.addAttribute("recentRuns", reportStore.findAll());
            return "index";
        }
    }

    @GetMapping("/report/{id}")
    public String report(@PathVariable String id, Model model) {
        TestRun testRun = reportStore.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Report not found: " + id));
        model.addAttribute("run", testRun);
        return "report";
    }

    public static class RunForm {
        private String baseUrl;
        private int registeredUsers;
        private double peakPercent;
        private String sourcePath = "";
        private List<EndpointRow> endpoints = new ArrayList<>();

        public static RunForm defaultForm() {
            RunForm form = new RunForm();
            form.setBaseUrl("http://localhost:8081");
            form.setRegisteredUsers(500);
            form.setPeakPercent(10.0);
            form.setSourcePath("");
            return form;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public int getRegisteredUsers() {
            return registeredUsers;
        }

        public void setRegisteredUsers(int registeredUsers) {
            this.registeredUsers = registeredUsers;
        }

        public double getPeakPercent() {
            return peakPercent;
        }

        public void setPeakPercent(double peakPercent) {
            this.peakPercent = peakPercent;
        }

        public String getSourcePath() {
            return sourcePath;
        }

        public void setSourcePath(String sourcePath) {
            this.sourcePath = sourcePath;
        }

        public List<EndpointRow> getEndpoints() {
            return endpoints;
        }

        public void setEndpoints(List<EndpointRow> endpoints) {
            this.endpoints = endpoints;
        }
    }

    public static class EndpointRow {
        private String method = "GET";
        private String path = "";
        private String body = "";
        private int weight = 1;

        public EndpointRow() {
        }

        public EndpointRow(String method, String path, String body, int weight) {
            this.method = method;
            this.path = path;
            this.body = body;
            this.weight = weight;
        }

        public String getMethod() {
            return method;
        }

        public void setMethod(String method) {
            this.method = method;
        }

        public String getPath() {
            return path;
        }

        public void setPath(String path) {
            this.path = path;
        }

        public String getBody() {
            return body;
        }

        public void setBody(String body) {
            this.body = body;
        }

        public int getWeight() {
            return weight;
        }

        public void setWeight(int weight) {
            this.weight = weight;
        }
    }
}
